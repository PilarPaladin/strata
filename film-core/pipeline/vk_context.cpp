#include "film_pipeline_impl.h"

#include "spv_bake_lut3d.h"
#include "spv_date_stamp.h"
#include "spv_demosaic.h"
#include "spv_dir_diffusion.h"
#include "spv_downsample.h"
#include "spv_emulsion_hybrid.h"
#include "spv_emulsion_montecarlo.h"
#include "spv_halation.h"
#include "spv_lens_core.h"
#include "spv_lens_ghosts.h"
#include "spv_lens_glare_mip.h"
#include "spv_microscope_sample.h"
#include "spv_output_transform.h"

#include "tile_scheduler.h"

#include <algorithm>
#include <array>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

namespace agx {

uint32_t FilmPipeline::Impl::findMemoryType(uint32_t typeBits, VkMemoryPropertyFlags required,
                        VkMemoryPropertyFlags preferred, bool* outCoherent) const {
    // First pass: required + preferred
    for (uint32_t i = 0; i < memProps.memoryTypeCount; ++i) {
        if ((typeBits & (1u << i)) != 0u) {
            const VkMemoryPropertyFlags f = memProps.memoryTypes[i].propertyFlags;
            if ((f & (required | preferred)) == (required | preferred)) {
                if (outCoherent) *outCoherent = (f & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0;
                return i;
            }
        }
    }
    // Fallback: required only
    for (uint32_t i = 0; i < memProps.memoryTypeCount; ++i) {
        if ((typeBits & (1u << i)) != 0u) {
            const VkMemoryPropertyFlags f = memProps.memoryTypes[i].propertyFlags;
            if ((f & required) == required) {
                if (outCoherent) *outCoherent = (f & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0;
                return i;
            }
        }
    }
    return UINT32_MAX;
}

void FilmPipeline::Impl::destroyBuffer(GpuBuffer& b) {
    if (!device) return;
    if (b.mapped && b.memory != VK_NULL_HANDLE) {
        vk.vkUnmapMemory(device, b.memory);
    }
    if (b.buffer != VK_NULL_HANDLE) {
        vk.vkDestroyBuffer(device, b.buffer, nullptr);
    }
    if (b.memory != VK_NULL_HANDLE) {
        vk.vkFreeMemory(device, b.memory, nullptr);
    }
    b = GpuBuffer{};
}

bool FilmPipeline::Impl::createHostBuffer(VkDeviceSize size, VkBufferUsageFlags usage, GpuBuffer& out, std::string* err) {
    destroyBuffer(out);
    const VkDeviceSize alignAtom = std::max<VkDeviceSize>(
        std::max<VkDeviceSize>(deviceLimits.nonCoherentAtomSize, 16u),
        std::max<VkDeviceSize>(deviceLimits.minStorageBufferOffsetAlignment,
                               deviceLimits.minUniformBufferOffsetAlignment));
    const VkDeviceSize rawSize = std::max<VkDeviceSize>(size, 64u);
    const VkDeviceSize allocSize = ((rawSize + alignAtom - 1u) / alignAtom) * alignAtom;

    VkBufferCreateInfo bci{};
    bci.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bci.size = allocSize;
    bci.usage = usage;
    bci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;

    if (vk.vkCreateBuffer(device, &bci, nullptr, &out.buffer) != VK_SUCCESS) {
        if (err) *err = "vkCreateBuffer failed";
        return false;
    }

    VkMemoryRequirements req{};
    vk.vkGetBufferMemoryRequirements(device, out.buffer, &req);

    bool coherent = false;
    const uint32_t memType = findMemoryType(
        req.memoryTypeBits,
        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT,
        VK_MEMORY_PROPERTY_HOST_COHERENT_BIT | VK_MEMORY_PROPERTY_HOST_CACHED_BIT,
        &coherent);
    if (memType == UINT32_MAX) {
        destroyBuffer(out);
        if (err) *err = "No suitable host-visible Vulkan memory type found";
        return false;
    }

    VkMemoryAllocateInfo mai{};
    mai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    mai.allocationSize = req.size;
    mai.memoryTypeIndex = memType;

    if (vk.vkAllocateMemory(device, &mai, nullptr, &out.memory) != VK_SUCCESS) {
        destroyBuffer(out);
        if (err) *err = "vkAllocateMemory failed for buffer";
        return false;
    }

    if (vk.vkBindBufferMemory(device, out.buffer, out.memory, 0) != VK_SUCCESS) {
        destroyBuffer(out);
        if (err) *err = "vkBindBufferMemory failed";
        return false;
    }

    // Map VK_WHOLE_SIZE so flush/invalidate with VK_WHOLE_SIZE satisfies VUID-VkMappedMemoryRange-size-01390
    // strictly on non-coherent memory heaps (Exynos AMD RDNA Xclipse & desktop GPUs).
    if (vk.vkMapMemory(device, out.memory, 0, VK_WHOLE_SIZE, 0, &out.mapped) != VK_SUCCESS) {
        destroyBuffer(out);
        if (err) *err = "vkMapMemory failed";
        return false;
    }

    out.size = allocSize;
    out.hostCoherent = coherent;
    return true;
}

void FilmPipeline::Impl::flushBuffer(const GpuBuffer& b) const {
    if (!b.hostCoherent && b.memory != VK_NULL_HANDLE) {
        VkMappedMemoryRange range{};
        range.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;
        range.memory = b.memory;
        range.offset = 0;
        range.size = VK_WHOLE_SIZE;
        vk.vkFlushMappedMemoryRanges(device, 1, &range);
    }
}

void FilmPipeline::Impl::invalidateBuffer(const GpuBuffer& b) const {
    if (!b.hostCoherent && b.memory != VK_NULL_HANDLE) {
        VkMappedMemoryRange range{};
        range.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;
        range.memory = b.memory;
        range.offset = 0;
        range.size = VK_WHOLE_SIZE;
        vk.vkInvalidateMappedMemoryRanges(device, 1, &range);
    }
}

void FilmPipeline::Impl::destroyImage(GpuImage& img) {
    if (!device) return;
    if (img.view != VK_NULL_HANDLE) {
        vk.vkDestroyImageView(device, img.view, nullptr);
    }
    if (img.image != VK_NULL_HANDLE) {
        vk.vkDestroyImage(device, img.image, nullptr);
    }
    if (img.memory != VK_NULL_HANDLE) {
        vk.vkFreeMemory(device, img.memory, nullptr);
    }
    img = GpuImage{};
}

bool FilmPipeline::Impl::createStorageImageRgba16f(uint32_t w, uint32_t h, GpuImage& out, std::string* err,
                               VkFormat format) {
    destroyImage(out);

    VkImageCreateInfo ici{};
    ici.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
    ici.imageType = VK_IMAGE_TYPE_2D;
    ici.format = format;
    ici.extent = {w, h, 1u};
    ici.mipLevels = 1;
    ici.arrayLayers = 1;
    ici.samples = VK_SAMPLE_COUNT_1_BIT;
    ici.tiling = VK_IMAGE_TILING_OPTIMAL;
    ici.usage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    ici.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    ici.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;

    if (vk.vkCreateImage(device, &ici, nullptr, &out.image) != VK_SUCCESS) {
        if (err) *err = "vkCreateImage (RGBA16F) failed";
        return false;
    }

    VkMemoryRequirements req{};
    vk.vkGetImageMemoryRequirements(device, out.image, &req);

    uint32_t memType = findMemoryType(
        req.memoryTypeBits,
        VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
        VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    if (memType == UINT32_MAX) {
        memType = findMemoryType(req.memoryTypeBits, 0, 0);
    }
    if (memType == UINT32_MAX) {
        destroyImage(out);
        if (err) *err = "No suitable device memory type for RGBA16F storage image";
        return false;
    }

    VkMemoryAllocateInfo mai{};
    mai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    mai.allocationSize = req.size;
    mai.memoryTypeIndex = memType;

    if (vk.vkAllocateMemory(device, &mai, nullptr, &out.memory) != VK_SUCCESS) {
        destroyImage(out);
        if (err) *err = "vkAllocateMemory failed for RGBA16F image";
        return false;
    }

    if (vk.vkBindImageMemory(device, out.image, out.memory, 0) != VK_SUCCESS) {
        destroyImage(out);
        if (err) *err = "vkBindImageMemory failed";
        return false;
    }

    VkImageViewCreateInfo vci{};
    vci.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO;
    vci.image = out.image;
    vci.viewType = VK_IMAGE_VIEW_TYPE_2D;
    vci.format = format;
    vci.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    if (vk.vkCreateImageView(device, &vci, nullptr, &out.view) != VK_SUCCESS) {
        destroyImage(out);
        if (err) *err = "vkCreateImageView failed";
        return false;
    }

    out.width = w;
    out.height = h;
    return true;
}

bool FilmPipeline::Impl::transitionImagesToGeneral(const std::vector<VkImage>& images, std::string* err) {
    if (images.empty()) return true;

    std::atomic<bool> noCancel{false};
    vk::ScopedQueueSlice slice(scheduler, GpuPriority::FOREGROUND_DARKROOM, noCancel);
    if (!slice.acquired()) return false;

    vk.vkResetFences(device, 1, &fence);
    vk.vkResetCommandBuffer(cmdBuf, 0);

    VkCommandBufferBeginInfo bi{};
    bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    vk.vkBeginCommandBuffer(cmdBuf, &bi);

    std::vector<VkImageMemoryBarrier> barriers(images.size());
    for (size_t i = 0; i < images.size(); ++i) {
        barriers[i].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barriers[i].srcAccessMask = 0;
        barriers[i].dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
        barriers[i].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        barriers[i].newLayout = VK_IMAGE_LAYOUT_GENERAL;
        barriers[i].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barriers[i].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barriers[i].image = images[i];
        barriers[i].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    }

    vk.vkCmdPipelineBarrier(
        cmdBuf,
        VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
        0, 0, nullptr, 0, nullptr,
        static_cast<uint32_t>(barriers.size()), barriers.data());

    vk.vkEndCommandBuffer(cmdBuf);

    VkSubmitInfo si{};
    si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    si.commandBufferCount = 1;
    si.pCommandBuffers = &cmdBuf;
    if (vk.vkQueueSubmit(computeQueue, 1, &si, fence) != VK_SUCCESS) {
        if (err) *err = "vkQueueSubmit failed for image layout transition";
        return false;
    }
    if (vk.vkWaitForFences(device, 1, &fence, VK_TRUE, 5'000'000'000ULL) != VK_SUCCESS) {
        if (vk.vkQueueWaitIdle) {
            vk.vkQueueWaitIdle(computeQueue);
        }
        if (err) *err = "vkWaitForFences failed for image layout transition";
        return false;
    }
    return true;
}

bool FilmPipeline::Impl::createComputePipeline(
    const char* name,
    const uint32_t* spvCode,
    size_t spvBytes,
    VkDescriptorSetLayout dsl,
    uint32_t pushConstantBytes,
    VkPipelineLayout& outLayout,
    VkPipeline& outPipe,
    std::string* err) {

    VkShaderModuleCreateInfo smci{};
    smci.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
    smci.codeSize = spvBytes;
    smci.pCode = spvCode;

    VkShaderModule shaderModule = VK_NULL_HANDLE;
    const VkResult smr = vk.vkCreateShaderModule(device, &smci, nullptr, &shaderModule);
    if (smr != VK_SUCCESS) {
        if (err) *err = std::string("vkCreateShaderModule failed for ") + name + " (VkResult=" + std::to_string(static_cast<int>(smr)) + ")";
        return false;
    }

    VkPushConstantRange pcr{};
    pcr.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    pcr.offset = 0;
    pcr.size = pushConstantBytes;

    VkPipelineLayoutCreateInfo plci{};
    plci.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
    plci.setLayoutCount = 1;
    plci.pSetLayouts = &dsl;
    plci.pushConstantRangeCount = pushConstantBytes > 0 ? 1u : 0u;
    plci.pPushConstantRanges = pushConstantBytes > 0 ? &pcr : nullptr;

    if (vk.vkCreatePipelineLayout(device, &plci, nullptr, &outLayout) != VK_SUCCESS) {
        vk.vkDestroyShaderModule(device, shaderModule, nullptr);
        if (err) *err = std::string("vkCreatePipelineLayout failed for ") + name;
        return false;
    }

    VkComputePipelineCreateInfo cpci{};
    cpci.sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO;
    cpci.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    cpci.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    cpci.stage.module = shaderModule;
    cpci.stage.pName = "main";
    cpci.layout = outLayout;

    const VkResult vr = vk.vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &cpci, nullptr, &outPipe);
    vk.vkDestroyShaderModule(device, shaderModule, nullptr);
    if (vr != VK_SUCCESS) {
        if (err) *err = std::string("vkCreateComputePipelines failed for ") + name + " (VkResult=" + std::to_string(static_cast<int>(vr)) + ")";
        return false;
    }
    return true;
}

VkDescriptorSetLayout FilmPipeline::Impl::createDsl(const std::vector<VkDescriptorSetLayoutBinding>& bindings) {
    VkDescriptorSetLayoutCreateInfo ci{};
    ci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
    ci.bindingCount = static_cast<uint32_t>(bindings.size());
    ci.pBindings = bindings.data();
    VkDescriptorSetLayout dsl = VK_NULL_HANDLE;
    if (vk.vkCreateDescriptorSetLayout(device, &ci, nullptr, &dsl) != VK_SUCCESS) {
        return VK_NULL_HANDLE;
    }
    return dsl;
}

VkDescriptorSet FilmPipeline::Impl::allocDescSet(VkDescriptorSetLayout dsl) {
    VkDescriptorSetAllocateInfo ai{};
    ai.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
    ai.descriptorPool = descPool;
    ai.descriptorSetCount = 1;
    ai.pSetLayouts = &dsl;
    VkDescriptorSet ds = VK_NULL_HANDLE;
    if (vk.vkAllocateDescriptorSets(device, &ai, &ds) != VK_SUCCESS) {
        return VK_NULL_HANDLE;
    }
    return ds;
}

// Helper: submit a single command buffer with GPU timestamping (slots 0 & 1)
bool FilmPipeline::Impl::submitTimedCommands(
    GpuPriority priority,
    const std::function<void(VkCommandBuffer)>& recordFn,
    float& outGpuMs,
    std::string* err) {

    vk::ScopedQueueSlice slice(scheduler, priority, cancelRequested);
    if (!slice.acquired()) {
        return false;
    }

    const auto wallStart = std::chrono::steady_clock::now();

    vk.vkResetFences(device, 1, &fence);
    vk.vkResetCommandBuffer(cmdBuf, 0);

    VkCommandBufferBeginInfo bi{};
    bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    if (vk.vkBeginCommandBuffer(cmdBuf, &bi) != VK_SUCCESS) {
        if (err) *err = "vkBeginCommandBuffer failed";
        return false;
    }

    if (timestampsSupported && queryPool != VK_NULL_HANDLE) {
        vk.vkCmdResetQueryPool(cmdBuf, queryPool, 0, 2);
        vk.vkCmdWriteTimestamp(cmdBuf, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queryPool, 0);
    }

    recordFn(cmdBuf);

    if (timestampsSupported && queryPool != VK_NULL_HANDLE) {
        vk.vkCmdWriteTimestamp(cmdBuf, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queryPool, 1);
    }

    if (vk.vkEndCommandBuffer(cmdBuf) != VK_SUCCESS) {
        if (err) *err = "vkEndCommandBuffer failed";
        return false;
    }

    VkSubmitInfo si{};
    si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    si.commandBufferCount = 1;
    si.pCommandBuffers = &cmdBuf;

    if (vk.vkQueueSubmit(computeQueue, 1, &si, fence) != VK_SUCCESS) {
        if (err) *err = "vkQueueSubmit failed";
        return false;
    }
    if (vk.vkWaitForFences(device, 1, &fence, VK_TRUE, 10'000'000'000ULL) != VK_SUCCESS) {
        if (vk.vkQueueWaitIdle) {
            vk.vkQueueWaitIdle(computeQueue);
        }
        if (err) *err = "vkWaitForFences timed out";
        return false;
    }

    const auto wallEnd = std::chrono::steady_clock::now();
    outGpuMs = std::chrono::duration<float, std::milli>(wallEnd - wallStart).count();

    if (timestampsSupported && queryPool != VK_NULL_HANDLE && timestampPeriodNs > 0.0f) {
        uint64_t ts[2] = {0, 0};
        const VkResult qr = vk.vkGetQueryPoolResults(
            device, queryPool, 0, 2, sizeof(ts), ts, sizeof(uint64_t),
            VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT);
        if (qr == VK_SUCCESS && ts[1] >= ts[0]) {
            outGpuMs = static_cast<float>(ts[1] - ts[0]) * timestampPeriodNs * 1e-6f;
        }
    }
    return true;
}

// -------------------------------------------------------------------------
// Descriptor Set Updates
// -------------------------------------------------------------------------
void FilmPipeline::Impl::updateDemosaicDescriptorSet() {
    VkDescriptorBufferInfo rawInfo{rawPixelBuf.buffer, 0, VK_WHOLE_SIZE};
    VkDescriptorBufferInfo gmDescInfo{gainMapDescBuf.buffer, 0, VK_WHOLE_SIZE};
    VkDescriptorBufferInfo gmDataInfo{gainMapDataBuf.buffer, 0, VK_WHOLE_SIZE};
    VkDescriptorImageInfo outImgInfo{VK_NULL_HANDLE, pass1FullImg.view, VK_IMAGE_LAYOUT_GENERAL};
    VkDescriptorBufferInfo uboInfo{pass1Ubo.buffer, 0, sizeof(Pass1ParamsUboData)};

    VkWriteDescriptorSet writes[5]{};
    writes[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, demosaicDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &rawInfo, nullptr};
    writes[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, demosaicDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &gmDescInfo, nullptr};
    writes[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, demosaicDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &gmDataInfo, nullptr};
    writes[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, demosaicDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outImgInfo, nullptr, nullptr};
    writes[4] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, demosaicDs, 4, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &uboInfo, nullptr};
    vk.vkUpdateDescriptorSets(device, 5, writes, 0, nullptr);
}

void FilmPipeline::Impl::updateHalationDescriptorSets() {
    if (pass1WorkImg.view == VK_NULL_HANDLE || pass2TempImg.view == VK_NULL_HANDLE ||
        pass2OutImg.view == VK_NULL_HANDLE) {
        return;
    }
    VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};
    {
        VkDescriptorImageInfo sceneInfo{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass2TempImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkWriteDescriptorSet w[4]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationHDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &sceneInfo, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationHDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &sceneInfo, nullptr, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationHDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
        w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationHDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
    }
    {
        VkDescriptorImageInfo sceneInfo{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo tmpInfo{VK_NULL_HANDLE, pass2TempImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkWriteDescriptorSet w[4]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationVDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &sceneInfo, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationVDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &tmpInfo, nullptr, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationVDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
        w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationVDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
    }
}

void FilmPipeline::Impl::updateDirDescriptorSets() {
    if (pass3RawImg.view == VK_NULL_HANDLE || pass2TempImg.view == VK_NULL_HANDLE ||
        pass3OutImg.view == VK_NULL_HANDLE) {
        return;
    }
    VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};
    {
        VkDescriptorImageInfo rawInfo{VK_NULL_HANDLE, pass3RawImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass2TempImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkWriteDescriptorSet w[4]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirHDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &rawInfo, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirHDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &rawInfo, nullptr, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirHDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
        w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirHDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
    }
    {
        VkDescriptorImageInfo rawInfo{VK_NULL_HANDLE, pass3RawImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo tmpInfo{VK_NULL_HANDLE, pass2TempImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass3OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkWriteDescriptorSet w[4]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirVDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &rawInfo, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirVDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &tmpInfo, nullptr, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirVDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
        w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirVDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
    }
}

void FilmPipeline::Impl::updatePass3RawDescriptorSets() {
    if (pass2OutImg.view == VK_NULL_HANDLE || pass3RawImg.view == VK_NULL_HANDLE) {
        return;
    }
    VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};
    {
        VkDescriptorImageInfo inInfo{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass3RawImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkWriteDescriptorSet w[3]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, emulsionDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &inInfo, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, emulsionDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, emulsionDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 3, w, 0, nullptr);
    }
    updateOutputPreviewDescriptorSet();
    updateDirDescriptorSets();
}

void FilmPipeline::Impl::updateMcDescriptorSet() {
    if (pass2OutImg.view == VK_NULL_HANDLE || pass3AccumImg.view == VK_NULL_HANDLE ||
        pass3RawImg.view == VK_NULL_HANDLE) {
        return;
    }
    VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};
    VkDescriptorImageInfo inInfo{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
    VkDescriptorImageInfo accInfo{VK_NULL_HANDLE, pass3AccumImg.view, VK_IMAGE_LAYOUT_GENERAL};
    VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass3RawImg.view, VK_IMAGE_LAYOUT_GENERAL};
    VkWriteDescriptorSet w[4]{};
    w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, mcDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &inInfo, nullptr, nullptr};
    w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, mcDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &accInfo, nullptr, nullptr};
    w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, mcDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
    w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, mcDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
    vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
}

void FilmPipeline::Impl::updateOutputPreviewDescriptorSet() {
    if (pass1WorkImg.view == VK_NULL_HANDLE || pass2OutImg.view == VK_NULL_HANDLE ||
        pass3RawImg.view == VK_NULL_HANDLE || rgbaOutBuf.buffer == VK_NULL_HANDLE) {
        return;
    }
    VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};
    VkDescriptorImageInfo p1Info{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
    VkDescriptorImageInfo p2Info{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
    VkDescriptorImageInfo p3Info{VK_NULL_HANDLE, pass3RawImg.view, VK_IMAGE_LAYOUT_GENERAL};
    VkDescriptorBufferInfo rgbaInfo{rgbaOutBuf.buffer, 0, VK_WHOLE_SIZE};
    VkDescriptorBufferInfo yInfo{p010YOutBuf.buffer, 0, VK_WHOLE_SIZE};
    VkDescriptorBufferInfo uvInfo{p010UVOutBuf.buffer, 0, VK_WHOLE_SIZE};
    VkWriteDescriptorSet w[7]{};
    w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p1Info, nullptr, nullptr};
    w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p2Info, nullptr, nullptr};
    w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p3Info, nullptr, nullptr};
    w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
    w[4] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 4, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &rgbaInfo, nullptr};
    w[5] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 5, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &yInfo, nullptr};
    w[6] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 6, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &uvInfo, nullptr};
    vk.vkUpdateDescriptorSets(device, 7, w, 0, nullptr);
}

bool FilmPipeline::Impl::ensurePass2TempImage(std::string* err) {
    if (pass2TempImg.view != VK_NULL_HANDLE &&
        pass2TempImg.width == workWidth && pass2TempImg.height == workHeight) {
        return true;
    }
    GpuImage tmp{};
    if (!createStorageImageRgba16f(workWidth, workHeight, tmp, err)) {
        return false;
    }
    if (!transitionImagesToGeneral({tmp.image}, err)) {
        destroyImage(tmp);
        return false;
    }
    destroyImage(pass2TempImg);
    pass2TempImg = tmp;
    updateHalationDescriptorSets();
    updateDirDescriptorSets();
    return true;
}

bool FilmPipeline::Impl::ensurePass3RawImage(std::string* err) {
    if (pass3RawImg.view != VK_NULL_HANDLE &&
        pass3RawImg.width == workWidth && pass3RawImg.height == workHeight) {
        return true;
    }
    GpuImage tmp{};
    if (!createStorageImageRgba16f(workWidth, workHeight, tmp, err)) {
        return false;
    }
    if (!transitionImagesToGeneral({tmp.image}, err)) {
        destroyImage(tmp);
        return false;
    }
    destroyImage(pass3RawImg);
    pass3RawImg = tmp;
    updatePass3RawDescriptorSets();
    updateMcDescriptorSet();
    return true;
}

bool FilmPipeline::Impl::ensurePass3AccumImage(std::string* err) {
    if (pass3AccumImg.view != VK_NULL_HANDLE &&
        pass3AccumImg.width == workWidth && pass3AccumImg.height == workHeight) {
        return true;
    }
    GpuImage tmp{};
    if (!createStorageImageRgba16f(workWidth, workHeight, tmp, err, VK_FORMAT_R32G32B32A32_SFLOAT)) {
        return false;
    }
    if (!transitionImagesToGeneral({tmp.image}, err)) {
        destroyImage(tmp);
        return false;
    }
    destroyImage(pass3AccumImg);
    pass3AccumImg = tmp;
    updateMcDescriptorSet();
    return true;
}

void FilmPipeline::Impl::updateWorkingDescriptorSets() {
    if (pass1FullImg.view == VK_NULL_HANDLE || pass1WorkImg.view == VK_NULL_HANDLE ||
        pass2OutImg.view == VK_NULL_HANDLE || pass3OutImg.view == VK_NULL_HANDLE) {
        return;
    }

    // Downsample: full -> work
    {
        VkDescriptorImageInfo srcInfo{VK_NULL_HANDLE, pass1FullImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo dstInfo{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkWriteDescriptorSet w[2]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, downsampleDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &srcInfo, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, downsampleDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &dstInfo, nullptr, nullptr};
        vk.vkUpdateDescriptorSets(device, 2, w, 0, nullptr);
    }

    // Quartz Date Stamp: in-place additive LED injection on pass1WorkImg (never mutates pass1FullImg!)
    {
        VkDescriptorImageInfo workInfo{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkWriteDescriptorSet w{};
        w = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dateStampDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &workInfo, nullptr, nullptr};
        vk.vkUpdateDescriptorSets(device, 1, &w, 0, nullptr);
    }

    VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};

    // 3D Grain Microscope Slab Sampler descriptor set: in=pass2Out, stockUbo, statsBuf, crystalBuf
    {
        VkDescriptorImageInfo inInfo{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorBufferInfo statsInfo{microscopeStatsBuf.buffer, 0, VK_WHOLE_SIZE};
        VkDescriptorBufferInfo crystInfo{microscopeCrystalBuf.buffer, 0, VK_WHOLE_SIZE};
        VkWriteDescriptorSet w[4]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, microscopeDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &inInfo, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, microscopeDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, microscopeDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &statsInfo, nullptr};
        w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, microscopeDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &crystInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
    }

    // Pass 4 Final Output descriptor set (reads pass1Work, pass2Out, pass3Out)
    {
        VkDescriptorImageInfo p1Info{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo p2Info{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo p3Info{VK_NULL_HANDLE, pass3OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorBufferInfo rgbaInfo{rgbaOutBuf.buffer, 0, VK_WHOLE_SIZE};
        VkDescriptorBufferInfo yInfo{p010YOutBuf.buffer, 0, VK_WHOLE_SIZE};
        VkDescriptorBufferInfo uvInfo{p010UVOutBuf.buffer, 0, VK_WHOLE_SIZE};
        VkWriteDescriptorSet w[7]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p1Info, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p2Info, nullptr, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p3Info, nullptr, nullptr};
        w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
        w[4] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 4, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &rgbaInfo, nullptr};
        w[5] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 5, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &yInfo, nullptr};
        w[6] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 6, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &uvInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 7, w, 0, nullptr);
    }

    updateHalationDescriptorSets();
    updatePass3RawDescriptorSets();
    updateMcDescriptorSet();

    if (glareBaseW > 0u && glareBaseH > 0u) {
        updateLensGlareDescriptorSets();
    }
}


bool FilmPipeline::Impl::ensureWorkingResources(
    uint32_t reqW, uint32_t reqH,
    uint32_t outW, uint32_t outH,
    bool needP010, std::string* err) {

    const VkDeviceSize neededRgbaBytes = static_cast<VkDeviceSize>(outW) * outH * 4u;
    const uint32_t strideY = (reqW + 1u) & ~1u;
    const VkDeviceSize neededYBytes = needP010
        ? static_cast<VkDeviceSize>(strideY) * reqH * sizeof(uint16_t)
        : 64u;
    const VkDeviceSize neededUVBytes = needP010
        ? static_cast<VkDeviceSize>(strideY) * ((reqH + 1u) / 2u) * sizeof(uint16_t)
        : 64u;

    bool changed = false;
    if (workWidth != reqW || workHeight != reqH ||
        pass1WorkImg.view == VK_NULL_HANDLE ||
        pass2OutImg.view == VK_NULL_HANDLE ||
        pass3OutImg.view == VK_NULL_HANDLE) {

        // Atomic temporary allocation: swap only when all 3 persistent working images succeed.
        // pass2TempImg, pass3RawImg, and pass3AccumImg (200 MB RGBA32F) are allocated lazily
        // per-pass and released on large FULL_RES frames to cut peak VRAM by ~50%!
        GpuImage newP1Work{}, newP2Out{}, newP3Out{};
        auto cleanupTemps = [&]() {
            destroyImage(newP1Work);
            destroyImage(newP2Out);
            destroyImage(newP3Out);
        };
        if (!createStorageImageRgba16f(reqW, reqH, newP1Work, err) ||
            !createStorageImageRgba16f(reqW, reqH, newP2Out, err) ||
            !createStorageImageRgba16f(reqW, reqH, newP3Out, err)) {
            cleanupTemps();
            return false;
        }
        if (!transitionImagesToGeneral({newP1Work.image, newP2Out.image, newP3Out.image}, err)) {
            cleanupTemps();
            return false;
        }

        destroyImage(pass1WorkImg);
        destroyImage(pass2TempImg);
        destroyImage(pass2OutImg);
        destroyImage(pass3AccumImg);
        destroyImage(pass3RawImg);
        destroyImage(pass3OutImg);

        pass1WorkImg = newP1Work;
        pass2OutImg = newP2Out;
        pass3OutImg = newP3Out;
        workWidth = reqW;
        workHeight = reqH;
        pass2CacheKey = Pass2CacheKey{};
        pass3CacheKey = Pass3CacheKey{};
        changed = true;
    }

    if (rgbaOutBuf.size < neededRgbaBytes || rgbaOutBuf.buffer == VK_NULL_HANDLE) {
        GpuBuffer newBuf{};
        if (!createHostBuffer(neededRgbaBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, newBuf, err)) {
            return false;
        }
        destroyBuffer(rgbaOutBuf);
        rgbaOutBuf = newBuf;
        changed = true;
    }
    if (p010YOutBuf.size < neededYBytes || p010YOutBuf.buffer == VK_NULL_HANDLE) {
        GpuBuffer newBuf{};
        if (!createHostBuffer(neededYBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, newBuf, err)) {
            return false;
        }
        destroyBuffer(p010YOutBuf);
        p010YOutBuf = newBuf;
        changed = true;
    }
    if (p010UVOutBuf.size < neededUVBytes || p010UVOutBuf.buffer == VK_NULL_HANDLE) {
        GpuBuffer newBuf{};
        if (!createHostBuffer(neededUVBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, newBuf, err)) {
            return false;
        }
        destroyBuffer(p010UVOutBuf);
        p010UVOutBuf = newBuf;
        changed = true;
    }

    if (changed) {
        updateWorkingDescriptorSets();
    }
    return true;
}

// Dispatches Pass 1 (demosaic + pre-demosaic GainMap + Camera->ACEScg) into pass1FullImg

void FilmPipeline::Impl::cleanup() {
    if (device != VK_NULL_HANDLE && vk.vkDeviceWaitIdle) {
        vk.vkDeviceWaitIdle(device);
    }

    destroyImage(pass1FullImg);
    destroyImage(pass1WorkImg);
    destroyImage(pass2TempImg);
    destroyImage(pass2OutImg);
    destroyImage(pass3AccumImg);
    destroyImage(pass3RawImg);
    destroyImage(pass3OutImg);
    for (auto& img : glareMipImg) destroyImage(img);
    for (auto& img : glareUpImg) destroyImage(img);
    glareBaseW = 0;
    glareBaseH = 0;

    destroyBuffer(rawPixelBuf);
    destroyBuffer(gainMapDescBuf);
    destroyBuffer(gainMapDataBuf);
    destroyBuffer(rgbaOutBuf);
    destroyBuffer(p010YOutBuf);
    destroyBuffer(p010UVOutBuf);
    destroyBuffer(pass1Ubo);
    destroyBuffer(stockUbo);
    destroyBuffer(lensUbo);
    destroyBuffer(lutStockUbo);
    destroyBuffer(lutOutBuf);
    destroyBuffer(lensEmitterGridBuf);
    destroyBuffer(lensTopEmitterBuf);
    destroyBuffer(microscopeStatsBuf);
    destroyBuffer(microscopeCrystalBuf);

    auto destroyPipe = [&](VkPipeline& p, VkPipelineLayout& pl) {
        if (p != VK_NULL_HANDLE) { vk.vkDestroyPipeline(device, p, nullptr); p = VK_NULL_HANDLE; }
        if (pl != VK_NULL_HANDLE) { vk.vkDestroyPipelineLayout(device, pl, nullptr); pl = VK_NULL_HANDLE; }
    };
    auto destroyDsl = [&](VkDescriptorSetLayout& d) {
        if (d != VK_NULL_HANDLE) { vk.vkDestroyDescriptorSetLayout(device, d, nullptr); d = VK_NULL_HANDLE; }
    };

    if (device != VK_NULL_HANDLE) {
        destroyPipe(demosaicPipe, demosaicPl);
        destroyPipe(downsamplePipe, downsamplePl);
        destroyPipe(lensCorePipe, lensCorePl);
        destroyPipe(lensGlarePipe, lensGlarePl);
        destroyPipe(lensGhostsPipe, lensGhostsPl);
        destroyPipe(dateStampPipe, dateStampPl);
        destroyPipe(halationPipe, halationPl);
        destroyPipe(hybridPipe, hybridPl);
        destroyPipe(mcPipe, mcPl);
        destroyPipe(microscopePipe, microscopePl);
        destroyPipe(dirPipe, dirPl);
        destroyPipe(outputPipe, outputPl);
        destroyPipe(lutPipe, lutPl);

        destroyDsl(demosaicDsl);
        destroyDsl(downsampleDsl);
        destroyDsl(lensCoreDsl);
        destroyDsl(lensGlareDsl);
        destroyDsl(lensGhostsDsl);
        destroyDsl(dateStampDsl);
        destroyDsl(halationDsl);
        destroyDsl(emulsionDsl);
        destroyDsl(microscopeDsl);
        destroyDsl(outputDsl);
        destroyDsl(lutDsl);

        if (linearSampler != VK_NULL_HANDLE) { vk.vkDestroySampler(device, linearSampler, nullptr); linearSampler = VK_NULL_HANDLE; }

        if (descPool != VK_NULL_HANDLE) { vk.vkDestroyDescriptorPool(device, descPool, nullptr); descPool = VK_NULL_HANDLE; }
        if (queryPool != VK_NULL_HANDLE) { vk.vkDestroyQueryPool(device, queryPool, nullptr); queryPool = VK_NULL_HANDLE; }
        if (lutQueryPool != VK_NULL_HANDLE) { vk.vkDestroyQueryPool(device, lutQueryPool, nullptr); lutQueryPool = VK_NULL_HANDLE; }
        if (fence != VK_NULL_HANDLE) { vk.vkDestroyFence(device, fence, nullptr); fence = VK_NULL_HANDLE; }
        if (lutFence != VK_NULL_HANDLE) { vk.vkDestroyFence(device, lutFence, nullptr); lutFence = VK_NULL_HANDLE; }
        if (lutCmdPool != VK_NULL_HANDLE) { vk.vkDestroyCommandPool(device, lutCmdPool, nullptr); lutCmdPool = VK_NULL_HANDLE; }
        if (cmdPool != VK_NULL_HANDLE) { vk.vkDestroyCommandPool(device, cmdPool, nullptr); cmdPool = VK_NULL_HANDLE; }

        vk.vkDestroyDevice(device, nullptr);
        device = VK_NULL_HANDLE;
    }

    if (instance != VK_NULL_HANDLE) {
        vk.vkDestroyInstance(instance, nullptr);
        instance = VK_NULL_HANDLE;
    }

    vk.unload();
    initialized = false;
    hasNegative = false;
    workWidth = 0;
    workHeight = 0;
    pass1CacheKey = Pass1CacheKey{};
    pass2CacheKey = Pass2CacheKey{};
    pass3CacheKey = Pass3CacheKey{};
    pass3CachedTotalCrystals = 0;
    pass3CachedEvalCrystals = 0;
}

FilmPipeline::FilmPipeline() : impl_(std::make_unique<Impl>()) {}

FilmPipeline::~FilmPipeline() {
    shutdown();
}

bool FilmPipeline::initialize(std::string* err) {
    std::scoped_lock lock(impl_->stateMutex, impl_->lutMutex);
    if (impl_->initialized) {
        return true;
    }

    if (!impl_->vk.loadGlobal(err)) {
        return false;
    }

    uint32_t loaderVersion = VK_API_VERSION_1_0;
    if (impl_->vk.vkEnumerateInstanceVersion) {
        impl_->vk.vkEnumerateInstanceVersion(&loaderVersion);
    }

    VkApplicationInfo appInfo{};
    appInfo.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    appInfo.pApplicationName = "Strata";
    appInfo.applicationVersion = VK_MAKE_VERSION(0, 1, 2);
    appInfo.pEngineName = "Strata FilmCore";
    appInfo.engineVersion = VK_MAKE_VERSION(0, 1, 2);
    // Request Vulkan 1.1 (cleanly supports Vulkan 1.1, 1.2, 1.3 & 1.4 GPUs including Adreno 730/S22 Ultra)
    appInfo.apiVersion = (loaderVersion >= VK_API_VERSION_1_1) ? VK_API_VERSION_1_1 : loaderVersion;

    // Optional VK_LAYER_KHRONOS_validation in debug builds or when STRATA_VK_VALIDATION=1 is set
    std::vector<const char*> enabledLayers;
    const bool wantValidation =
#if !defined(NDEBUG)
        true;
#else
        (std::getenv("STRATA_VK_VALIDATION") != nullptr);
#endif
    if (wantValidation && impl_->vk.vkEnumerateInstanceLayerProperties) {
        uint32_t layerCount = 0;
        if (impl_->vk.vkEnumerateInstanceLayerProperties(&layerCount, nullptr) == VK_SUCCESS && layerCount > 0) {
            std::vector<VkLayerProperties> availLayers(layerCount);
            if (impl_->vk.vkEnumerateInstanceLayerProperties(&layerCount, availLayers.data()) == VK_SUCCESS) {
                for (const auto& lp : availLayers) {
                    if (std::strcmp(lp.layerName, "VK_LAYER_KHRONOS_validation") == 0) {
                        enabledLayers.push_back("VK_LAYER_KHRONOS_validation");
                        impl_->validationLayerEnabled = true;
                        break;
                    }
                }
            }
        }
    }

    VkInstanceCreateInfo ici{};
    ici.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ici.pApplicationInfo = &appInfo;
    ici.enabledLayerCount = static_cast<uint32_t>(enabledLayers.size());
    ici.ppEnabledLayerNames = enabledLayers.empty() ? nullptr : enabledLayers.data();

    if (impl_->vk.vkCreateInstance(&ici, nullptr, &impl_->instance) != VK_SUCCESS) {
        // Fallback without validation layer if layer initialization failed
        if (!enabledLayers.empty()) {
            ici.enabledLayerCount = 0;
            ici.ppEnabledLayerNames = nullptr;
            impl_->validationLayerEnabled = false;
            if (impl_->vk.vkCreateInstance(&ici, nullptr, &impl_->instance) != VK_SUCCESS) {
                if (err) *err = "vkCreateInstance failed";
                impl_->cleanup();
                return false;
            }
        } else {
            if (err) *err = "vkCreateInstance failed";
            impl_->cleanup();
            return false;
        }
    }

    if (!impl_->vk.loadInstance(impl_->instance, err)) {
        impl_->cleanup();
        return false;
    }

    uint32_t devCount = 0;
    impl_->vk.vkEnumeratePhysicalDevices(impl_->instance, &devCount, nullptr);
    if (devCount == 0) {
        if (err) *err = "No Vulkan physical devices found";
        impl_->cleanup();
        return false;
    }

    std::vector<VkPhysicalDevice> devices(devCount);
    impl_->vk.vkEnumeratePhysicalDevices(impl_->instance, &devCount, devices.data());

    // Select best compute-capable GPU across Adreno, Exynos AMD RDNA Xclipse, and desktop GPUs,
    // validating required storage/sampled image format features and compute workgroup limits.
    int bestScore = -1;
    for (VkPhysicalDevice pd : devices) {
        VkPhysicalDeviceProperties props{};
        impl_->vk.vkGetPhysicalDeviceProperties(pd, &props);

        // Verify compute shader workgroup, shared memory (4096 B in output_transform.comp), and push constant limits
        if (props.limits.maxComputeWorkGroupInvocations < 256u ||
            props.limits.maxComputeWorkGroupSize[0] < 16u ||
            props.limits.maxComputeWorkGroupSize[1] < 16u ||
            props.limits.maxComputeSharedMemorySize < 4096u ||
            props.limits.maxPushConstantsSize < 72u) {
            continue;
        }

        // Verify RGBA16F (storage + sampled + linear filter) and RGBA32F (storage) format features
        VkFormatProperties fp16{};
        VkFormatProperties fp32{};
        impl_->vk.vkGetPhysicalDeviceFormatProperties(pd, VK_FORMAT_R16G16B16A16_SFLOAT, &fp16);
        impl_->vk.vkGetPhysicalDeviceFormatProperties(pd, VK_FORMAT_R32G32B32A32_SFLOAT, &fp32);
        constexpr VkFormatFeatureFlags kReq16f =
            VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT |
            VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
            VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
        if ((fp16.optimalTilingFeatures & kReq16f) != kReq16f ||
            (fp32.optimalTilingFeatures & VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT) == 0u) {
            continue;
        }

        uint32_t qfCount = 0;
        impl_->vk.vkGetPhysicalDeviceQueueFamilyProperties(pd, &qfCount, nullptr);
        std::vector<VkQueueFamilyProperties> qfProps(qfCount);
        impl_->vk.vkGetPhysicalDeviceQueueFamilyProperties(pd, &qfCount, qfProps.data());

        uint32_t chosenQf = UINT32_MAX;
        for (uint32_t q = 0; q < qfCount; ++q) {
            if ((qfProps[q].queueFlags & VK_QUEUE_COMPUTE_BIT) != 0u) {
                chosenQf = q;
                if ((qfProps[q].queueFlags & VK_QUEUE_GRAPHICS_BIT) != 0u) {
                    break;
                }
            }
        }
        if (chosenQf == UINT32_MAX) {
            continue;
        }

        int score = 10;
        if (props.deviceType == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU) score = 100;
        else if (props.deviceType == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU) score = 80;
        else if (props.deviceType == VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU) score = 40;
        else if (props.deviceType == VK_PHYSICAL_DEVICE_TYPE_CPU) score = 20;

        if (score > bestScore) {
            bestScore = score;
            impl_->physicalDevice = pd;
            impl_->computeQueueFamily = chosenQf;
            impl_->gpuName = props.deviceName;
            impl_->deviceLimits = props.limits;
            impl_->timestampPeriodNs = props.limits.timestampPeriod;
            impl_->timestampsSupported = (qfProps[chosenQf].timestampValidBits > 0) &&
                                         (props.limits.timestampPeriod > 0.0f) &&
                                         (props.limits.timestampComputeAndGraphics == VK_TRUE);
        }
    }

    if (impl_->physicalDevice == VK_NULL_HANDLE) {
        if (err) *err = "No compatible Vulkan compute GPU with RGBA16F/RGBA32F storage image support found";
        impl_->cleanup();
        return false;
    }

    // Query subgroup properties (Wave32 on AMD RDNA Xclipse vs Wave64 on Adreno) — all 13 shaders
    // are subgroup-size-independent (zero subgroup ballot/shuffle ops).
    if (impl_->vk.vkGetPhysicalDeviceProperties2) {
        VkPhysicalDeviceSubgroupProperties sgProps{};
        sgProps.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES;
        VkPhysicalDeviceProperties2 props2{};
        props2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
        props2.pNext = &sgProps;
        impl_->vk.vkGetPhysicalDeviceProperties2(impl_->physicalDevice, &props2);
        impl_->subgroupSize = sgProps.subgroupSize;
    }

    impl_->vk.vkGetPhysicalDeviceMemoryProperties(impl_->physicalDevice, &impl_->memProps);

    const float queuePriority = 1.0f;
    VkDeviceQueueCreateInfo qci{};
    qci.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
    qci.queueFamilyIndex = impl_->computeQueueFamily;
    qci.queueCount = 1;
    qci.pQueuePriorities = &queuePriority;

    // Pure Vulkan 1.1 device creation (all 13 shaders compile to SPIR-V 1.3 with zero
    // Vulkan 1.2/1.3-exclusive features or extensions like maintenance4/synchronization2).
    VkDeviceCreateInfo dci{};
    dci.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
    dci.pNext = nullptr;
    dci.queueCreateInfoCount = 1;
    dci.pQueueCreateInfos = &qci;

    if (impl_->vk.vkCreateDevice(impl_->physicalDevice, &dci, nullptr, &impl_->device) != VK_SUCCESS) {
        if (err) *err = "vkCreateDevice failed";
        impl_->cleanup();
        return false;
    }

    if (!impl_->vk.loadDevice(impl_->device, err)) {
        impl_->cleanup();
        return false;
    }

    impl_->vk.vkGetDeviceQueue(impl_->device, impl_->computeQueueFamily, 0, &impl_->computeQueue);

    // Command pool & command buffers
    VkCommandPoolCreateInfo cpci{};
    cpci.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    cpci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    cpci.queueFamilyIndex = impl_->computeQueueFamily;
    if (impl_->vk.vkCreateCommandPool(impl_->device, &cpci, nullptr, &impl_->cmdPool) != VK_SUCCESS ||
        impl_->vk.vkCreateCommandPool(impl_->device, &cpci, nullptr, &impl_->lutCmdPool) != VK_SUCCESS) {
        if (err) *err = "vkCreateCommandPool failed";
        impl_->cleanup();
        return false;
    }

    VkCommandBufferAllocateInfo cbai{};
    cbai.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cbai.commandPool = impl_->cmdPool;
    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbai.commandBufferCount = 1;
    if (impl_->vk.vkAllocateCommandBuffers(impl_->device, &cbai, &impl_->cmdBuf) != VK_SUCCESS) {
        if (err) *err = "vkAllocateCommandBuffers(cmdBuf) failed";
        impl_->cleanup();
        return false;
    }
    cbai.commandPool = impl_->lutCmdPool;
    if (impl_->vk.vkAllocateCommandBuffers(impl_->device, &cbai, &impl_->lutCmdBuf) != VK_SUCCESS) {
        if (err) *err = "vkAllocateCommandBuffers(lutCmdBuf) failed";
        impl_->cleanup();
        return false;
    }

    VkFenceCreateInfo fci{};
    fci.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    if (impl_->vk.vkCreateFence(impl_->device, &fci, nullptr, &impl_->fence) != VK_SUCCESS ||
        impl_->vk.vkCreateFence(impl_->device, &fci, nullptr, &impl_->lutFence) != VK_SUCCESS) {
        if (err) *err = "vkCreateFence failed";
        impl_->cleanup();
        return false;
    }

    if (impl_->timestampsSupported) {
        VkQueryPoolCreateInfo qpci{};
        qpci.sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO;
        qpci.queryType = VK_QUERY_TYPE_TIMESTAMP;
        qpci.queryCount = 8;
        if (impl_->vk.vkCreateQueryPool(impl_->device, &qpci, nullptr, &impl_->queryPool) != VK_SUCCESS ||
            impl_->vk.vkCreateQueryPool(impl_->device, &qpci, nullptr, &impl_->lutQueryPool) != VK_SUCCESS) {
            impl_->timestampsSupported = false;
        }
    }

    // Descriptor Pool (ample for Pass 1, 1.5A/B/C, 2, 3A/B/C, Microscope, 4 & LUT3D)
    VkDescriptorPoolSize poolSizes[4]{};
    poolSizes[0] = {VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 64};
    poolSizes[1] = {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 128};
    poolSizes[2] = {VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 48};
    poolSizes[3] = {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 32};

    VkDescriptorPoolCreateInfo dpci{};
    dpci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
    dpci.maxSets = 64;
    dpci.poolSizeCount = 4;
    dpci.pPoolSizes = poolSizes;
    if (impl_->vk.vkCreateDescriptorPool(impl_->device, &dpci, nullptr, &impl_->descPool) != VK_SUCCESS) {
        if (err) *err = "vkCreateDescriptorPool failed";
        impl_->cleanup();
        return false;
    }

    // Hardware bilinear clamp-to-edge sampler for Pass 1.5 TMU texture cache acceleration
    VkSamplerCreateInfo sci{};
    sci.sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
    sci.magFilter = VK_FILTER_LINEAR;
    sci.minFilter = VK_FILTER_LINEAR;
    sci.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST;
    sci.addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    sci.addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    sci.maxLod = 1.0f;
    if (impl_->vk.vkCreateSampler(impl_->device, &sci, nullptr, &impl_->linearSampler) != VK_SUCCESS) {
        if (err) *err = "vkCreateSampler failed";
        impl_->cleanup();
        return false;
    }

    // Create Descriptor Set Layouts
    impl_->demosaicDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {4, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->downsampleDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->lensCoreDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,          1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,         1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->lensGlareDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,          1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,          1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,         1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->lensGhostsDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,          1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,         1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,         1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {4, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,         1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->dateStampDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,          1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->halationDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->emulsionDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->microscopeDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->outputDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {4, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {5, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {6, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->lutDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });

    if (!impl_->demosaicDsl || !impl_->downsampleDsl || !impl_->lensCoreDsl ||
        !impl_->lensGlareDsl || !impl_->lensGhostsDsl || !impl_->dateStampDsl || !impl_->halationDsl ||
        !impl_->emulsionDsl || !impl_->microscopeDsl || !impl_->outputDsl || !impl_->lutDsl) {
        if (err) *err = "Failed to create Vulkan descriptor set layouts";
        impl_->cleanup();
        return false;
    }

    // Create all 13 Vulkan 1.1 Compute Pipelines from embedded SPIR-V 1.3
    std::string pipeErrors;
    auto makePipe = [&](const char* name, const uint32_t* code, size_t bytes,
                        VkDescriptorSetLayout dsl, uint32_t pcBytes,
                        VkPipelineLayout& pl, VkPipeline& p) {
        std::string pe;
        if (!impl_->createComputePipeline(name, code, bytes, dsl, pcBytes, pl, p, &pe)) {
            if (!pipeErrors.empty()) pipeErrors += "; ";
            pipeErrors += pe;
        }
    };
    makePipe("demosaic", spv::kSpv_demosaic, spv::kSpv_demosaic_size, impl_->demosaicDsl, 0, impl_->demosaicPl, impl_->demosaicPipe);
    makePipe("downsample", spv::kSpv_downsample, spv::kSpv_downsample_size, impl_->downsampleDsl, sizeof(DownsamplePushConstants), impl_->downsamplePl, impl_->downsamplePipe);
    makePipe("lens_core", spv::kSpv_lens_core, spv::kSpv_lens_core_size, impl_->lensCoreDsl, sizeof(LensCorePushConstants), impl_->lensCorePl, impl_->lensCorePipe);
    makePipe("lens_glare_mip", spv::kSpv_lens_glare_mip, spv::kSpv_lens_glare_mip_size, impl_->lensGlareDsl, sizeof(LensGlarePushConstants), impl_->lensGlarePl, impl_->lensGlarePipe);
    makePipe("lens_ghosts", spv::kSpv_lens_ghosts, spv::kSpv_lens_ghosts_size, impl_->lensGhostsDsl, sizeof(LensGhostPushConstants), impl_->lensGhostsPl, impl_->lensGhostsPipe);
    makePipe("date_stamp", spv::kSpv_date_stamp, spv::kSpv_date_stamp_size, impl_->dateStampDsl, sizeof(DateStampPushConstants), impl_->dateStampPl, impl_->dateStampPipe);
    makePipe("halation", spv::kSpv_halation, spv::kSpv_halation_size, impl_->halationDsl, sizeof(HalationPushConstants), impl_->halationPl, impl_->halationPipe);
    makePipe("emulsion_hybrid", spv::kSpv_emulsion_hybrid, spv::kSpv_emulsion_hybrid_size, impl_->emulsionDsl, sizeof(HybridPushConstants), impl_->hybridPl, impl_->hybridPipe);
    makePipe("emulsion_montecarlo", spv::kSpv_emulsion_montecarlo, spv::kSpv_emulsion_montecarlo_size, impl_->halationDsl, sizeof(vk::MonteCarloPushConstants), impl_->mcPl, impl_->mcPipe);
    makePipe("microscope_sample", spv::kSpv_microscope_sample, spv::kSpv_microscope_sample_size, impl_->microscopeDsl, sizeof(MicroscopePushConstants), impl_->microscopePl, impl_->microscopePipe);
    makePipe("dir_diffusion", spv::kSpv_dir_diffusion, spv::kSpv_dir_diffusion_size, impl_->halationDsl, sizeof(DirDiffusionPushConstants), impl_->dirPl, impl_->dirPipe);
    makePipe("output_transform", spv::kSpv_output_transform, spv::kSpv_output_transform_size, impl_->outputDsl, sizeof(vk::OutputPushConstants), impl_->outputPl, impl_->outputPipe);
    makePipe("bake_lut3d", spv::kSpv_bake_lut3d, spv::kSpv_bake_lut3d_size, impl_->lutDsl, sizeof(BakeLutPushConstants), impl_->lutPl, impl_->lutPipe);
    if (!pipeErrors.empty()) {
        if (err) *err = pipeErrors;
        impl_->cleanup();
        return false;
    }

    // Allocate Descriptor Sets
    impl_->demosaicDs = impl_->allocDescSet(impl_->demosaicDsl);
    impl_->downsampleDs = impl_->allocDescSet(impl_->downsampleDsl);
    impl_->lensCoreToWorkDs = impl_->allocDescSet(impl_->lensCoreDsl);
    impl_->lensGlareExtractDs = impl_->allocDescSet(impl_->lensGlareDsl);
    for (size_t k = 0; k < 4; ++k) {
        impl_->lensGlareDownDs[k] = impl_->allocDescSet(impl_->lensGlareDsl);
        impl_->lensGlareUpDs[k] = impl_->allocDescSet(impl_->lensGlareDsl);
    }
    impl_->lensGhostsDs = impl_->allocDescSet(impl_->lensGhostsDsl);
    impl_->dateStampDs = impl_->allocDescSet(impl_->dateStampDsl);
    impl_->halationHDs = impl_->allocDescSet(impl_->halationDsl);
    impl_->halationVDs = impl_->allocDescSet(impl_->halationDsl);
    impl_->emulsionDs = impl_->allocDescSet(impl_->emulsionDsl);
    impl_->mcDs = impl_->allocDescSet(impl_->halationDsl);
    impl_->microscopeDs = impl_->allocDescSet(impl_->microscopeDsl);
    impl_->dirHDs = impl_->allocDescSet(impl_->halationDsl);
    impl_->dirVDs = impl_->allocDescSet(impl_->halationDsl);
    impl_->outputDs = impl_->allocDescSet(impl_->outputDsl);
    impl_->outputPreviewDs = impl_->allocDescSet(impl_->outputDsl);
    impl_->lutDs = impl_->allocDescSet(impl_->lutDsl);

    // Persistent UBOs, 33x33x33 LUT output, Pass 1.5 Ghost buffers & 3D Microscope slab buffers
    constexpr VkDeviceSize kLutBytes = 33u * 33u * 33u * 4u;
    constexpr VkDeviceSize kMicroscopeCrystalBytes =
        static_cast<VkDeviceSize>(kMaxMicroscopeCrystals) * sizeof(MicroscopeCrystal);
    if (!impl_->createHostBuffer(sizeof(Pass1ParamsUboData), VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, impl_->pass1Ubo, err) ||
        !impl_->createHostBuffer(sizeof(FilmStockUBO), VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, impl_->stockUbo, err) ||
        !impl_->createHostBuffer(sizeof(LensOpticsUboData), VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, impl_->lensUbo, err) ||
        !impl_->createHostBuffer(sizeof(FilmStockUBO), VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, impl_->lutStockUbo, err) ||
        !impl_->createHostBuffer(kLutBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->lutOutBuf, err) ||
        !impl_->createHostBuffer(kLensEmitterGridBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->lensEmitterGridBuf, err) ||
        !impl_->createHostBuffer(kLensTopEmitterBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->lensTopEmitterBuf, err) ||
        !impl_->createHostBuffer(sizeof(MicroscopeStatsGpu), VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->microscopeStatsBuf, err) ||
        !impl_->createHostBuffer(kMicroscopeCrystalBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->microscopeCrystalBuf, err)) {
        impl_->cleanup();
        return false;
    }

    // Bind persistent LUT3D descriptor set once
    {
        VkDescriptorBufferInfo lutUboInfo{impl_->lutStockUbo.buffer, 0, sizeof(FilmStockUBO)};
        VkDescriptorBufferInfo lutOutInfo{impl_->lutOutBuf.buffer, 0, VK_WHOLE_SIZE};
        VkWriteDescriptorSet w[2]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, impl_->lutDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &lutUboInfo, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, impl_->lutDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &lutOutInfo, nullptr};
        impl_->vk.vkUpdateDescriptorSets(impl_->device, 2, w, 0, nullptr);
    }

    impl_->initialized = true;
    return true;
}

void FilmPipeline::shutdown() {
    cancelCurrentRender();
    std::scoped_lock lock(impl_->stateMutex, impl_->lutMutex);
    impl_->cleanup();
}

} // namespace agx

#pragma once

#include <agx/film_pipeline.h>

#include "gpu_scheduler.h"
#include "pipeline_gpu_types.h"
#include "vk_loader.h"

#include <array>
#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

namespace agx {

struct FilmPipeline::Impl {
    vk::VkDispatch vk{};
    VkInstance instance = VK_NULL_HANDLE;
    VkPhysicalDevice physicalDevice = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    uint32_t computeQueueFamily = UINT32_MAX;
    VkQueue computeQueue = VK_NULL_HANDLE;
    VkPhysicalDeviceMemoryProperties memProps{};
    VkPhysicalDeviceLimits deviceLimits{};
    uint32_t subgroupSize = 0; // Queried via VkPhysicalDeviceSubgroupProperties (32 RDNA Xclipse / 64 Adreno)
    bool validationLayerEnabled = false;
    float timestampPeriodNs = 0.0f;
    bool timestampsSupported = false;
    std::string gpuName = "Uninitialized";
    bool initialized = false;

    VkCommandPool cmdPool = VK_NULL_HANDLE;
    VkCommandPool lutCmdPool = VK_NULL_HANDLE;
    VkCommandBuffer cmdBuf = VK_NULL_HANDLE;
    VkCommandBuffer lutCmdBuf = VK_NULL_HANDLE;
    VkFence fence = VK_NULL_HANDLE;
    VkFence lutFence = VK_NULL_HANDLE;
    VkQueryPool queryPool = VK_NULL_HANDLE;
    VkQueryPool lutQueryPool = VK_NULL_HANDLE;
    VkDescriptorPool descPool = VK_NULL_HANDLE;

    // Layouts & Compute Pipelines
    VkDescriptorSetLayout demosaicDsl = VK_NULL_HANDLE;
    VkPipelineLayout demosaicPl = VK_NULL_HANDLE;
    VkPipeline demosaicPipe = VK_NULL_HANDLE;
    VkDescriptorSet demosaicDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout downsampleDsl = VK_NULL_HANDLE;
    VkPipelineLayout downsamplePl = VK_NULL_HANDLE;
    VkPipeline downsamplePipe = VK_NULL_HANDLE;
    VkDescriptorSet downsampleDs = VK_NULL_HANDLE;

    // Pass 1.5A/B/C Patent Lens Optics pipelines, sampler & descriptor sets
    VkSampler linearSampler = VK_NULL_HANDLE;
    VkDescriptorSetLayout lensCoreDsl = VK_NULL_HANDLE;
    VkPipelineLayout lensCorePl = VK_NULL_HANDLE;
    VkPipeline lensCorePipe = VK_NULL_HANDLE;
    VkDescriptorSet lensCoreToWorkDs = VK_NULL_HANDLE;  // writes directly to pass1WorkImg

    VkDescriptorSetLayout lensGlareDsl = VK_NULL_HANDLE;
    VkPipelineLayout lensGlarePl = VK_NULL_HANDLE;
    VkPipeline lensGlarePipe = VK_NULL_HANDLE;
    VkDescriptorSet lensGlareExtractDs = VK_NULL_HANDLE;
    std::array<VkDescriptorSet, 4> lensGlareDownDs{};
    std::array<VkDescriptorSet, 4> lensGlareUpDs{};

    VkDescriptorSetLayout lensGhostsDsl = VK_NULL_HANDLE;
    VkPipelineLayout lensGhostsPl = VK_NULL_HANDLE;
    VkPipeline lensGhostsPipe = VK_NULL_HANDLE;
    VkDescriptorSet lensGhostsDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout dateStampDsl = VK_NULL_HANDLE;
    VkPipelineLayout dateStampPl = VK_NULL_HANDLE;
    VkPipeline dateStampPipe = VK_NULL_HANDLE;
    VkDescriptorSet dateStampDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout halationDsl = VK_NULL_HANDLE;
    VkPipelineLayout halationPl = VK_NULL_HANDLE;
    VkPipeline halationPipe = VK_NULL_HANDLE;
    VkDescriptorSet halationHDs = VK_NULL_HANDLE;
    VkDescriptorSet halationVDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout emulsionDsl = VK_NULL_HANDLE;
    VkPipelineLayout hybridPl = VK_NULL_HANDLE;
    VkPipeline hybridPipe = VK_NULL_HANDLE;
    VkPipelineLayout mcPl = VK_NULL_HANDLE;
    VkPipeline mcPipe = VK_NULL_HANDLE;
    VkDescriptorSet emulsionDs = VK_NULL_HANDLE;
    VkDescriptorSet mcDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout microscopeDsl = VK_NULL_HANDLE;
    VkPipelineLayout microscopePl = VK_NULL_HANDLE;
    VkPipeline microscopePipe = VK_NULL_HANDLE;
    VkDescriptorSet microscopeDs = VK_NULL_HANDLE;

    VkPipelineLayout dirPl = VK_NULL_HANDLE;
    VkPipeline dirPipe = VK_NULL_HANDLE;
    VkDescriptorSet dirHDs = VK_NULL_HANDLE;
    VkDescriptorSet dirVDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout outputDsl = VK_NULL_HANDLE;
    VkPipelineLayout outputPl = VK_NULL_HANDLE;
    VkPipeline outputPipe = VK_NULL_HANDLE;
    VkDescriptorSet outputDs = VK_NULL_HANDLE;
    VkDescriptorSet outputPreviewDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout lutDsl = VK_NULL_HANDLE;
    VkPipelineLayout lutPl = VK_NULL_HANDLE;
    VkPipeline lutPipe = VK_NULL_HANDLE;
    VkDescriptorSet lutDs = VK_NULL_HANDLE;

    // Persistent UBOs, LUT, Lens Optics & Microscope buffers
    GpuBuffer pass1Ubo{};
    GpuBuffer stockUbo{};
    GpuBuffer lensUbo{};
    GpuBuffer lutStockUbo{};
    GpuBuffer lutOutBuf{};
    GpuBuffer lensEmitterGridBuf{};
    GpuBuffer lensTopEmitterBuf{};
    GpuBuffer microscopeStatsBuf{};
    GpuBuffer microscopeCrystalBuf{};

    // Active negative VRAM resources (Pass 1 full-res cache, cropped to ActiveArea)
    bool hasNegative = false;
    uint64_t negativeLoadGen = 0;
    DngMetadata activeMeta{};
    uint32_t activeLeft = 0;
    uint32_t activeTop = 0;
    uint32_t activeWidth = 0;
    uint32_t activeHeight = 0;
    Pass1CacheKey pass1CacheKey{};
    Pass2CacheKey pass2CacheKey{};
    Pass3CacheKey pass3CacheKey{};
    uint64_t pass3CachedTotalCrystals = 0;
    uint64_t pass3CachedEvalCrystals = 0;
    uint32_t pass3CachedCrystalsPerLayer = 0;
    uint32_t pass3CachedSubmitCount = 0;
    float pass3CachedAvgSubmitMs = 0.0f;
    uint32_t pass2CropW = 0;
    uint32_t pass2CropH = 0;
    GpuBuffer rawPixelBuf{};
    GpuBuffer gainMapDescBuf{};
    GpuBuffer gainMapDataBuf{};
    uint32_t gainMapCount = 0;
    GpuImage pass1FullImg{};

    // Reusable working pass images (sized to active proxy/full/ROI resolution)
    uint32_t workWidth = 0;
    uint32_t workHeight = 0;
    GpuImage pass1WorkImg{};
    GpuImage pass2TempImg{};
    GpuImage pass2OutImg{};
    GpuImage pass3AccumImg{};
    GpuImage pass3RawImg{};
    GpuImage pass3OutImg{};

    // Lazy Pass 1.5B Dual-Kawase 5-level glare mip pyramid (only allocated when Lens != Off)
    uint32_t glareBaseW = 0;
    uint32_t glareBaseH = 0;
    std::array<GpuImage, 5> glareMipImg{};
    std::array<GpuImage, 4> glareUpImg{};

    // Reusable output buffers
    GpuBuffer rgbaOutBuf{};
    GpuBuffer p010YOutBuf{};
    GpuBuffer p010UVOutBuf{};

    // Stock UBO overrides for calibration harness
    std::array<bool, static_cast<size_t>(StockId::COUNT)> hasOverride{};
    std::array<FilmStockUBO, static_cast<size_t>(StockId::COUNT)> overrideUbos{};

    // Synchronization & GPU Priority Scheduling
    vk::GpuScheduler scheduler{};
    std::atomic<bool> cancelRequested{false};
    std::atomic<uint64_t> renderGeneration{0};
    std::mutex stateMutex{};
    std::mutex lutMutex{};

    // Vulkan resource & descriptor helpers (vk_context.cpp)
    uint32_t findMemoryType(uint32_t typeBits, VkMemoryPropertyFlags required,
                            VkMemoryPropertyFlags preferred, bool* outCoherent = nullptr) const;
    void destroyBuffer(GpuBuffer& b);
    bool createHostBuffer(VkDeviceSize size, VkBufferUsageFlags usage, GpuBuffer& out, std::string* err);
    void flushBuffer(const GpuBuffer& b) const;
    void invalidateBuffer(const GpuBuffer& b) const;
    void destroyImage(GpuImage& img);
    bool createStorageImageRgba16f(uint32_t w, uint32_t h, GpuImage& out, std::string* err,
                                   VkFormat format = VK_FORMAT_R16G16B16A16_SFLOAT);
    bool transitionImagesToGeneral(const std::vector<VkImage>& images, std::string* err);
    bool createComputePipeline(
        const char* name,
        const uint32_t* spvCode,
        size_t spvBytes,
        VkDescriptorSetLayout dsl,
        uint32_t pushConstantBytes,
        VkPipelineLayout& outLayout,
        VkPipeline& outPipe,
        std::string* err);
    VkDescriptorSetLayout createDsl(const std::vector<VkDescriptorSetLayoutBinding>& bindings);
    VkDescriptorSet allocDescSet(VkDescriptorSetLayout dsl);
    bool submitTimedCommands(
        GpuPriority priority,
        const std::function<void(VkCommandBuffer)>& recordFn,
        float& outGpuMs,
        std::string* err);

    void updateDemosaicDescriptorSet();
    void updateHalationDescriptorSets();
    void updateDirDescriptorSets();
    void updatePass3RawDescriptorSets();
    void updateMcDescriptorSet();
    void updateOutputPreviewDescriptorSet();
    bool ensurePass2TempImage(std::string* err);
    bool ensurePass3RawImage(std::string* err);
    bool ensurePass3AccumImage(std::string* err);
    void updateWorkingDescriptorSets();
    bool ensureWorkingResources(
        uint32_t reqW, uint32_t reqH,
        uint32_t outW, uint32_t outH,
        bool needP010, std::string* err);
    void cleanup();

    // Pass 1.5 Patent Lens Optics helpers (pass_optics.cpp)
    void updateLensGlareDescriptorSets();
    bool ensureLensGlareResources(uint32_t cropW, uint32_t cropH, std::string* err);
    bool runPass1_5Optics(
        const PreparedGeometry& geom,
        const DarkroomParams& params,
        GpuPriority priority,
        float& outPass1_5Ms,
        std::string* err);

    // Core Pass 1 & Render orchestration (film_pipeline.cpp)
    bool runPass1(
        WbMode wbMode,
        float stockNativeKelvin,
        float tempShiftK,
        float tintShift,
        GpuPriority priority,
        float& outPass1Ms,
        std::string* err);
    const FilmStockUBO& resolveStockUbo(StockId id) const;
    FrameOutput renderInternal(
        const DarkroomParams& params,
        GpuPriority priority,
        const std::function<void(const TileProgressEvent&, const uint8_t*)>& onTile,
        const std::function<void(const DevelopmentPassEvent&, const uint8_t*)>& onPass,
        bool useProgressiveBath);
};

} // namespace agx

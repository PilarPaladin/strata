#include "film_pipeline_impl.h"

#include <lens_profiles.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <string>
#include <vector>

namespace agx {

LensOpticsUboData buildLensOpticsUbo(uint32_t lensProfileId, float opticalStopF, float& outTotalGlareW) {
    LensOpticsUboData ubo{};
    const LensProfile& prof = getLensProfile(lensProfileId);
    const OpticalStopParams stop = interpolateOpticalStop(prof, opticalStopF);

    for (int i = 0; i < 3; ++i) {
        ubo.ap1ToLmsRow0[i] = optics::kAp1ToLmsRowMajor[0 + i];
        ubo.ap1ToLmsRow1[i] = optics::kAp1ToLmsRowMajor[3 + i];
        ubo.ap1ToLmsRow2[i] = optics::kAp1ToLmsRowMajor[6 + i];
        ubo.lmsToAp1Row0[i] = optics::kLmsToAp1RowMajor[0 + i];
        ubo.lmsToAp1Row1[i] = optics::kLmsToAp1RowMajor[3 + i];
        ubo.lmsToAp1Row2[i] = optics::kLmsToAp1RowMajor[6 + i];
    }

    for (uint32_t i = 0; i < optics::kNumRadialSamples; ++i) {
        ubo.distortionLut[i] = prof.distortionLut[i];
        ubo.vignettingLut[i] = stop.vignetting[i];
        ubo.comaTanSigmaLut[i] = stop.comaTangentialSigma[i];
        ubo.comaSagSigmaLut[i] = stop.comaSagittalSigma[i];
        ubo.comaTanSkewLut[i] = stop.comaTangentialSkew[i];
        ubo.lcaLmsLut[i][0] = prof.lcaLmsLut[i][0];
        ubo.lcaLmsLut[i][1] = prof.lcaLmsLut[i][1];
        ubo.lcaLmsLut[i][2] = prof.lcaLmsLut[i][2];
        ubo.lcaLmsLut[i][3] = 0.0f;
    }

    float totalGlare = 0.0f;
    for (int i = 0; i < 4; ++i) {
        ubo.glareWeights03[i] = stop.glareMipWeights[i];
        totalGlare += stop.glareMipWeights[i];
    }
    ubo.glareWeights4Meta[0] = stop.glareMipWeights[4];
    totalGlare += stop.glareMipWeights[4];
    totalGlare = std::clamp(totalGlare, 0.0f, 0.45f);
    ubo.glareWeights4Meta[1] = totalGlare;
    ubo.glareWeights4Meta[2] = stop.sphericalGlowStrength;
    ubo.glareWeights4Meta[3] = stop.veilingGlare;
    outTotalGlareW = totalGlare;

    ubo.ghostMeta[0] = static_cast<float>(std::min(prof.ghostCount, optics::kNumGhostPaths));
    ubo.ghostMeta[1] = static_cast<float>(prof.irisBlades);
    ubo.ghostMeta[2] = stop.ghostRadiusScale;
    ubo.ghostMeta[3] = 0.0f;

    for (uint32_t i = 0; i < optics::kNumGhostPaths; ++i) {
        const LensGhostPath& gp = prof.ghosts[i];
        ubo.ghostGeom[i][0] = gp.axisScale;
        ubo.ghostGeom[i][1] = gp.blurRadius;
        ubo.ghostGeom[i][2] = gp.intensity;
        ubo.ghostGeom[i][3] = gp.catsEyeClip;
        ubo.ghostTint[i][0] = gp.tintAP1[0];
        ubo.ghostTint[i][1] = gp.tintAP1[1];
        ubo.ghostTint[i][2] = gp.tintAP1[2];
        ubo.ghostTint[i][3] = 0.0f;
    }
    return ubo;
}

void FilmPipeline::Impl::updateLensGlareDescriptorSets() {
    if (pass1FullImg.view == VK_NULL_HANDLE || pass1WorkImg.view == VK_NULL_HANDLE ||
        glareMipImg[0].view == VK_NULL_HANDLE || glareUpImg[0].view == VK_NULL_HANDLE) {
        return;
    }
    VkDescriptorBufferInfo lensInfo{lensUbo.buffer, 0, sizeof(LensOpticsUboData)};

    // Pass 1.5A Lens Core descriptor set (sampled uPass1Full + sampled glareUpImg[0] -> pass1WorkImg)
    {
        VkDescriptorImageInfo fullInfo{linearSampler, pass1FullImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo workInfo{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo glareInfo{linearSampler, glareUpImg[0].view, VK_IMAGE_LAYOUT_GENERAL};
        VkWriteDescriptorSet w[4]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensCoreToWorkDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, &fullInfo, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensCoreToWorkDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &workInfo, nullptr, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensCoreToWorkDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &lensInfo, nullptr};
        w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensCoreToWorkDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, &glareInfo, nullptr, nullptr};
        vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
    }

    // Pass 1.5C Lens Ghosts descriptor set (sampled uPass1Full -> composites ghosts into quarter-res glareUpImg[0])
    {
        VkDescriptorImageInfo fullInfo{linearSampler, pass1FullImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo glareUpInfo{VK_NULL_HANDLE, glareUpImg[0].view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorBufferInfo gridInfo{lensEmitterGridBuf.buffer, 0, VK_WHOLE_SIZE};
        VkDescriptorBufferInfo topInfo{lensTopEmitterBuf.buffer, 0, VK_WHOLE_SIZE};
        VkWriteDescriptorSet w[5]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensGhostsDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, &fullInfo, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensGhostsDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &glareUpInfo, nullptr, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensGhostsDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &lensInfo, nullptr};
        w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensGhostsDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &gridInfo, nullptr};
        w[4] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensGhostsDs, 4, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &topInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 5, w, 0, nullptr);
    }

    auto bindGlare = [&](VkDescriptorSet ds, VkImageView src0, VkImageView src1, VkImageView dst) {
        VkDescriptorImageInfo s0{linearSampler, src0, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo s1{VK_NULL_HANDLE, src1, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo d0{VK_NULL_HANDLE, dst, VK_IMAGE_LAYOUT_GENERAL};
        VkWriteDescriptorSet w[4]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, ds, 0, 0, 1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, &s0, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, ds, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &s1, nullptr, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, ds, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &d0, nullptr, nullptr};
        w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, ds, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &lensInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
    };

    bindGlare(lensGlareExtractDs, pass1FullImg.view, pass1FullImg.view, glareMipImg[0].view);
    for (size_t k = 0; k < 4; ++k) {
        bindGlare(lensGlareDownDs[k], glareMipImg[k].view, glareMipImg[k].view, glareMipImg[k + 1].view);
    }
    bindGlare(lensGlareUpDs[3], glareMipImg[4].view, glareMipImg[3].view, glareUpImg[3].view);
    bindGlare(lensGlareUpDs[2], glareUpImg[3].view, glareMipImg[2].view, glareUpImg[2].view);
    bindGlare(lensGlareUpDs[1], glareUpImg[2].view, glareMipImg[1].view, glareUpImg[1].view);
    bindGlare(lensGlareUpDs[0], glareUpImg[1].view, glareMipImg[0].view, glareUpImg[0].view);
}

bool FilmPipeline::Impl::ensureLensGlareResources(uint32_t cropW, uint32_t cropH, std::string* err) {
    // Consistent fixed 480 px long edge across PROXY_2MP, FULL_RES, and ROI_TILE_1TO1
    // so Dual-Kawase spherical glow & veiling glare angular radii match identically!
    constexpr uint32_t kFixedGlareLongEdge = 480u;
    uint32_t baseW = kFixedGlareLongEdge;
    uint32_t baseH = kFixedGlareLongEdge;
    if (cropW >= cropH) {
        baseW = kFixedGlareLongEdge;
        baseH = std::clamp(
            static_cast<uint32_t>(std::round(static_cast<double>(kFixedGlareLongEdge) * cropH / std::max(cropW, 1u))) & ~1u,
            32u, kFixedGlareLongEdge);
    } else {
        baseH = kFixedGlareLongEdge;
        baseW = std::clamp(
            static_cast<uint32_t>(std::round(static_cast<double>(kFixedGlareLongEdge) * cropW / std::max(cropH, 1u))) & ~1u,
            32u, kFixedGlareLongEdge);
    }

    if (glareBaseW == baseW && glareBaseH == baseH && glareMipImg[0].view != VK_NULL_HANDLE) {
        return true;
    }

    // Atomic temporary allocation: swap only after all 9 images create & transition cleanly
    std::array<GpuImage, 5> newMips{};
    std::array<GpuImage, 4> newUps{};
    auto cleanupTemps = [&]() {
        for (auto& img : newMips) destroyImage(img);
        for (auto& img : newUps) destroyImage(img);
    };

    std::vector<VkImage> toTransition;
    uint32_t mw = baseW;
    uint32_t mh = baseH;
    for (size_t k = 0; k < 5; ++k) {
        if (!createStorageImageRgba16f(mw, mh, newMips[k], err)) {
            cleanupTemps();
            return false;
        }
        toTransition.push_back(newMips[k].image);
        if (k < 4) {
            if (!createStorageImageRgba16f(mw, mh, newUps[k], err)) {
                cleanupTemps();
                return false;
            }
            toTransition.push_back(newUps[k].image);
        }
        mw = std::max(4u, mw / 2u);
        mh = std::max(4u, mh / 2u);
    }
    if (!transitionImagesToGeneral(toTransition, err)) {
        cleanupTemps();
        return false;
    }
    for (auto& img : glareMipImg) destroyImage(img);
    for (auto& img : glareUpImg) destroyImage(img);
    glareMipImg = newMips;
    glareUpImg = newUps;
    glareBaseW = baseW;
    glareBaseH = baseH;
    updateLensGlareDescriptorSets();
    return true;
}

// Runs Pass 1.5A (lens_core) + Pass 1.5B (5-level Dual-Kawase glare) + Pass 1.5C (polygon ghosts)
// in a single Vulkan command buffer submission with hardware VkQueryPool timing.
bool FilmPipeline::Impl::runPass1_5Optics(
    const PreparedGeometry& geom,
    const DarkroomParams& params,
    GpuPriority priority,
    float& outPass1_5Ms,
    std::string* err) {

    float totalGlareW = 0.0f;
    const LensProfile& prof = getLensProfile(params.lensProfileId);
    const LensOpticsUboData ubo = buildLensOpticsUbo(params.lensProfileId, params.opticalStopF, totalGlareW);
    std::memcpy(lensUbo.mapped, &ubo, sizeof(ubo));
    flushBuffer(lensUbo);

    const bool runGhosts = (ubo.ghostMeta[0] > 0.5f);

    if (!ensureLensGlareResources(geom.cropW, geom.cropH, err)) {
        return false;
    }

    const float exposureScale = std::pow(2.0f, params.exposureEv);
    const bool isRoi = (params.renderScale == RenderScale::ROI_TILE_1TO1);

    // Compute real 24mm->35mm overscanned boxes clamped cleanly inside uPass1Full
    auto makeOverscanBox = [&](float factor, float& ox, float& oy, float& sx, float& sy) {
        const float cx = static_cast<float>(geom.cropOriginX) + 0.5f * static_cast<float>(geom.cropW);
        const float cy = static_cast<float>(geom.cropOriginY) + 0.5f * static_cast<float>(geom.cropH);
        const float wantW = std::min(static_cast<float>(geom.fullW), static_cast<float>(geom.cropW) * factor);
        const float wantH = std::min(static_cast<float>(geom.fullH), static_cast<float>(geom.cropH) * factor);
        ox = std::clamp(cx - 0.5f * wantW, 0.0f, std::max(0.0f, static_cast<float>(geom.fullW) - wantW));
        oy = std::clamp(cy - 0.5f * wantH, 0.0f, std::max(0.0f, static_cast<float>(geom.fullH) - wantH));
        sx = std::max(wantW, 1.0f);
        sy = std::max(wantH, 1.0f);
    };

    float glareOx = 0.f, glareOy = 0.f, glareSx = 1.f, glareSy = 1.f;
    makeOverscanBox(1.25f, glareOx, glareOy, glareSx, glareSy);

    float ghostOx = 0.f, ghostOy = 0.f, ghostSx = 1.f, ghostSy = 1.f;
    makeOverscanBox(1.35f, ghostOx, ghostOy, ghostSx, ghostSy);

    const float targetOriginX = static_cast<float>(geom.cropOriginX + (isRoi ? geom.roiX : 0u));
    const float targetOriginY = static_cast<float>(geom.cropOriginY + (isRoi ? geom.roiY : 0u));
    const float targetSpanX = static_cast<float>(isRoi ? geom.reqW : geom.cropW);
    const float targetSpanY = static_cast<float>(isRoi ? geom.reqH : geom.cropH);

    LensCorePushConstants corePc{};
    corePc.fullWidth = geom.fullW;
    corePc.fullHeight = geom.fullH;
    corePc.dstWidth = geom.reqW;
    corePc.dstHeight = geom.reqH;
    corePc.cropOriginX = geom.cropOriginX;
    corePc.cropOriginY = geom.cropOriginY;
    corePc.cropWidth = geom.cropW;
    corePc.cropHeight = geom.cropH;
    corePc.roiX = geom.roiX;
    corePc.roiY = geom.roiY;
    corePc.isRoiMode = isRoi ? 1u : 0u;
    corePc.exposureScale = exposureScale;
    corePc.glareUvMinX = (targetOriginX - glareOx) / glareSx;
    corePc.glareUvMinY = (targetOriginY - glareOy) / glareSy;
    corePc.glareUvSpanX = targetSpanX / glareSx;
    corePc.glareUvSpanY = targetSpanY / glareSy;
    corePc.totalGlareW = totalGlareW;
    // When cropFactor ~1.0 (full 24mm sensor), scale radial sampling inward by min(distRatio(1.0), 1.0)
    // so barrel-distorted retrofocus lenses (Super Speed / Nikkor-O) never clamp/smear sensor borders.
    const float clampedCrop = std::clamp(params.cropFactor, 1.0f, 4.0f);
    corePc.autoFitScale = (clampedCrop < 1.04f)
        ? std::min(prof.distortionLut[optics::kNumRadialSamples - 1u], 1.0f)
        : 1.0f;

    const float cropCenterX = static_cast<float>(geom.cropOriginX) + 0.5f * static_cast<float>(geom.cropW);
    const float cropCenterY = static_cast<float>(geom.cropOriginY) + 0.5f * static_cast<float>(geom.cropH);
    const float invHalfDiag = 1.0f / std::max(
        0.5f * std::hypot(static_cast<float>(geom.cropW), static_cast<float>(geom.cropH)), 1.0f);
    const float saFrac = (totalGlareW > 1e-5f)
        ? std::clamp(ubo.glareWeights4Meta[2] / totalGlareW, 0.0f, 1.0f)
        : 0.0f;

    auto imgBarrier = [&](VkCommandBuffer cb, VkImage img) {
        VkImageMemoryBarrier b{};
        b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        b.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
        b.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
        b.newLayout = VK_IMAGE_LAYOUT_GENERAL;
        b.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.image = img;
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        vk.vkCmdPipelineBarrier(
            cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            0, 0, nullptr, 0, nullptr, 1, &b);
    };

    auto bufBarrier = [&](VkCommandBuffer cb, VkBuffer buf) {
        VkBufferMemoryBarrier bb{};
        bb.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
        bb.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        bb.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        bb.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        bb.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        bb.buffer = buf;
        bb.offset = 0;
        bb.size = VK_WHOLE_SIZE;
        vk.vkCmdPipelineBarrier(
            cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            0, 0, nullptr, 1, &bb, 0, nullptr);
    };

    return submitTimedCommands(
        priority,
        [&](VkCommandBuffer cb) {
            // --- Pass 1.5B: Quarter-Res 5-Level Dual-Kawase Spherical Glow & Veiling Glare Pyramid ---
            vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGlarePipe);

            // Stage 0: Extract overscanned base -> glareMip[0]
            LensGlarePushConstants gPc{};
            gPc.srcWidth = geom.fullW;
            gPc.srcHeight = geom.fullH;
            gPc.dstWidth = glareMipImg[0].width;
            gPc.dstHeight = glareMipImg[0].height;
            gPc.stage = 0u;
            gPc.param0 = glareOx;
            gPc.param1 = glareOy;
            gPc.param2 = glareSx;
            gPc.param3 = glareSy;
            gPc.exposureScale = exposureScale;
            gPc.cropCenterX = cropCenterX;
            gPc.cropCenterY = cropCenterY;
            gPc.invHalfDiag = invHalfDiag;
            gPc.saFrac = saFrac;
            vk.vkCmdBindDescriptorSets(
                cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGlarePl, 0, 1, &lensGlareExtractDs, 0, nullptr);
            vk.vkCmdPushConstants(cb, lensGlarePl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(gPc), &gPc);
            vk.vkCmdDispatch(cb, divCeil(gPc.dstWidth, 16u), divCeil(gPc.dstHeight, 16u), 1u);
            imgBarrier(cb, glareMipImg[0].image);

            // Stage 1: 4 Dual-Kawase Downsamples (mip[0] -> mip[1..4])
            for (size_t k = 0; k < 4; ++k) {
                LensGlarePushConstants dPc{};
                dPc.srcWidth = glareMipImg[k].width;
                dPc.srcHeight = glareMipImg[k].height;
                dPc.dstWidth = glareMipImg[k + 1].width;
                dPc.dstHeight = glareMipImg[k + 1].height;
                dPc.stage = 1u;
                vk.vkCmdBindDescriptorSets(
                    cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGlarePl, 0, 1, &lensGlareDownDs[k], 0, nullptr);
                vk.vkCmdPushConstants(cb, lensGlarePl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(dPc), &dPc);
                vk.vkCmdDispatch(cb, divCeil(dPc.dstWidth, 16u), divCeil(dPc.dstHeight, 16u), 1u);
                imgBarrier(cb, glareMipImg[k + 1].image);
            }

            // Stage 2: 4 Dual-Kawase Upsamples + Weighted Accumulation (mip[4] -> up[3..0])
            const float w[5] = {
                ubo.glareWeights03[0], ubo.glareWeights03[1], ubo.glareWeights03[2],
                ubo.glareWeights03[3], ubo.glareWeights4Meta[0]
            };
            for (int k = 3; k >= 0; --k) {
                LensGlarePushConstants uPc{};
                uPc.srcWidth = (k == 3) ? glareMipImg[4].width : glareUpImg[k + 1].width;
                uPc.srcHeight = (k == 3) ? glareMipImg[4].height : glareUpImg[k + 1].height;
                uPc.dstWidth = glareUpImg[k].width;
                uPc.dstHeight = glareUpImg[k].height;
                uPc.stage = 2u;
                uPc.param0 = w[k];
                uPc.param1 = (k == 3) ? w[4] : 1.0f;
                vk.vkCmdBindDescriptorSets(
                    cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGlarePl, 0, 1, &lensGlareUpDs[k], 0, nullptr);
                vk.vkCmdPushConstants(cb, lensGlarePl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(uPc), &uPc);
                vk.vkCmdDispatch(cb, divCeil(uPc.dstWidth, 16u), divCeil(uPc.dstHeight, 16u), 1u);
                imgBarrier(cb, glareUpImg[k].image);
            }

            // --- Pass 1.5C: Overscanned 96x72 Bright-Emitter -> Two-Bounce Polygon Ghosts into glareUpImg[0] ---
            if (runGhosts) {
                vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGhostsPipe);
                vk.vkCmdBindDescriptorSets(
                    cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGhostsPl, 0, 1, &lensGhostsDs, 0, nullptr);

                LensGhostPushConstants ghPc{};
                ghPc.fullWidth = geom.fullW;
                ghPc.fullHeight = geom.fullH;
                ghPc.dstWidth = glareUpImg[0].width;
                ghPc.dstHeight = glareUpImg[0].height;
                ghPc.cropOriginX = geom.cropOriginX;
                ghPc.cropOriginY = geom.cropOriginY;
                ghPc.cropWidth = geom.cropW;
                ghPc.cropHeight = geom.cropH;
                ghPc.roiX = geom.roiX;
                ghPc.roiY = geom.roiY;
                ghPc.isRoiMode = 0u;
                ghPc.overscanOriginX = ghostOx;
                ghPc.overscanOriginY = ghostOy;
                ghPc.overscanSpanX = ghostSx;
                ghPc.overscanSpanY = ghostSy;
                ghPc.exposureScale = exposureScale;
                ghPc.ghostThreshold = 1.55f;

                // Stage 0: Extract 96x72 emitter grid from 1.35x overscan
                ghPc.stage = 0u;
                vk.vkCmdPushConstants(cb, lensGhostsPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(ghPc), &ghPc);
                vk.vkCmdDispatch(cb, divCeil(kLensGhostGridW, 16u), divCeil(kLensGhostGridH, 16u), 1u);
                bufBarrier(cb, lensEmitterGridBuf.buffer);

                // Stage 1: Deterministic 32-zone bright emitter selection
                ghPc.stage = 1u;
                vk.vkCmdPushConstants(cb, lensGhostsPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(ghPc), &ghPc);
                vk.vkCmdDispatch(cb, 1u, 1u, 1u);
                bufBarrier(cb, lensTopEmitterBuf.buffer);

                // Stage 2: Render polygon aperture ghosts into glareUpImg[0] using glare overscan coords
                ghPc.stage = 2u;
                ghPc.overscanOriginX = glareOx;
                ghPc.overscanOriginY = glareOy;
                ghPc.overscanSpanX = glareSx;
                ghPc.overscanSpanY = glareSy;
                vk.vkCmdPushConstants(cb, lensGhostsPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(ghPc), &ghPc);
                vk.vkCmdDispatch(cb, divCeil(glareUpImg[0].width, 16u), divCeil(glareUpImg[0].height, 16u), 1u);
                imgBarrier(cb, glareUpImg[0].image);
            }

            // --- Pass 1.5A: Single Full-Res Core Optics + Fused Glare/Ghost Composite -> pass1WorkImg ---
            vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensCorePipe);
            vk.vkCmdBindDescriptorSets(
                cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensCorePl, 0, 1, &lensCoreToWorkDs, 0, nullptr);
            vk.vkCmdPushConstants(
                cb, lensCorePl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(corePc), &corePc);
            vk.vkCmdDispatch(cb, divCeil(geom.reqW, 16u), divCeil(geom.reqH, 16u), 1u);
            imgBarrier(cb, pass1WorkImg.image);
        },
        outPass1_5Ms,
        err);
}


} // namespace agx

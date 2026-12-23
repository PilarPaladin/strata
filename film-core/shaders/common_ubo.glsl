#ifndef AGX_COMMON_UBO_GLSL
#define AGX_COMMON_UBO_GLSL

// Must match agx::FilmStockUBO byte-for-byte (std140, 26 * 16 = 416 bytes)
struct FilmStockData {
    vec4 stockMeta;          // [0] nativeKelvin, [1] isMonochrome, [2] isSlidePositive, [3] baseIso
    vec4 halationParams;     // [0] threshold, [1] strength, [2] radiusFracInner, [3] radiusFracOuter
    vec4 halationTint;       // [0..2] tint RGB, [3] outerWeight
    vec4 hdDMin;             // [0..2] C/M/Y dMin
    vec4 hdDMax;             // [0..2] C/M/Y dMax
    vec4 hdGamma;            // [0..2] C/M/Y gamma, [3] midGrayLogE
    vec4 hdLogEOffset;       // [0..2] C/M/Y log10(E) midpoint
    vec4 hdToe;              // [0..2] C/M/Y toe slope factor
    vec4 hdShoulder;         // [0..2] C/M/Y shoulder slope factor
    vec4 dirMatrixRow0;      // 3x3 DIR coupler inhibition matrix
    vec4 dirMatrixRow1;
    vec4 dirMatrixRow2;
    vec4 grainParams;        // [0] pitchFrac, [1] amplitude, [2] shadowBias, [3] chromaCoupling
    vec4 mcCrystalParams;    // [0] crystalsPerCell, [1] logRadiusMean, [2] logRadiusSigma, [3] latentThreshold
    vec4 mcSensitivity;      // [0..2] layer photon sensitivity, [3] dyeCloudScale
    vec4 mcLayerDMax;        // [0..2] MC max developed density, [3] single-crystal weight
    vec4 printCurveParams;   // [0] printGamma, [1] printExposure, [2] printBlackPoint, [3] printToeSoftness
    vec4 dyeMatrixRow0;      // 3x3 spectral dye absorption / print color matrix
    vec4 dyeMatrixRow1;
    vec4 dyeMatrixRow2;
    vec4 bwSpectralWeights;  // [0..2] panchromatic R,G,B weights, [3] silver warm tint
    vec4 mcStrataWeights;    // [0] wFast, [1] wMed, [2] wSlow, [3] fogProb
    vec4 mcStrataLogSpeed;   // [0] log10ShiftFast, [1] log10ShiftMed, [2] log10ShiftSlow, [3] crystalVolumeExp
    vec4 mcStrataRadius;     // [0] logRFast, [1] logRMed, [2] logRSlow, [3] couplerExhaustion
    vec4 dirSpatialParams;   // [0] radiusFrac, [1] intraAcutance, [2] interStrength, [3] depthAtten
    vec4 labChemistry;       // [0] pushPullStops [-2..+3], [1] bleachBypass [0..1], [2] blackPoint [-0.5..+1.0], [3] reserved
};

// -----------------------------------------------------------------------------
// Stateless PCG32 PRNG + Box-Muller + Safe Poisson Sampler (FP32 / uint32)
// -----------------------------------------------------------------------------
uint pcgHash(uint v) {
    uint state = v * 747796405u + 2891336453u;
    uint word = ((state >> ((state >> 28u) + 4u)) ^ state) * 277803737u;
    return (word >> 22u) ^ word;
}

uint pcgNext(inout uint state) {
    state = state * 747796405u + 2891336453u;
    uint word = ((state >> ((state >> 28u) + 4u)) ^ state) * 277803737u;
    return (word >> 22u) ^ word;
}

float pcgFloat01(inout uint state) {
    // 24-bit mantissa uniform in [0, 1)
    return float(pcgNext(state) >> 8u) * (1.0 / 16777216.0);
}

uint pcgSeed5(uint a, uint b, uint c, uint d, uint e) {
    uint s = pcgHash(a ^ 0x9E3779B9u);
    s = pcgHash(s ^ b + 0x85EBCA6Bu);
    s = pcgHash(s ^ c + 0xC2B2AE35u);
    s = pcgHash(s ^ d + 0x27D4EB2Fu);
    s = pcgHash(s ^ e + 0x165667B1u);
    return s;
}

vec2 sampleNormal2(inout uint state) {
    float u1 = max(pcgFloat01(state), 1e-6);
    float u2 = pcgFloat01(state);
    float r = sqrt(-2.0 * log(u1));
    float theta = 6.28318530718 * u2;
    return vec2(r * cos(theta), r * sin(theta));
}

// Exact Erlang-k / Gamma(k,1) Poisson arrival threshold test:
// Mathematically identical to P(Poisson(lambda) >= k) for all lambda >= 0.
bool testPoissonThresholdErlang(float lambda, int k, inout uint rng) {
    if (lambda <= 0.0) {
        return false;
    }
    float negLogProd = 0.0;
    for (int i = 0; i < k; ++i) {
        negLogProd -= log(max(pcgFloat01(rng), 1e-7));
    }
    return negLogProd <= lambda;
}

// Partitions total crystals/cell across Fast (0), Medium (1), Slow (2) speed strata identically
// for Pass 3B (emulsion_montecarlo.comp) and 3D Grain Microscope (microscope_sample.comp).
ivec3 computeStrataCrystalCounts(int totalCrystals, vec3 rawWeights, out vec3 outNormWeights) {
    vec3 w = max(rawWeights, vec3(0.05));
    w /= (w.x + w.y + w.z);
    outNormWeights = w;
    int nFast = max(4, int(round(float(totalCrystals) * w.x)));
    int nMed  = max(4, int(round(float(totalCrystals) * w.y)));
    int nSlow = max(4, totalCrystals - nFast - nMed);
    return ivec3(nFast, nMed, nSlow);
}

// -----------------------------------------------------------------------------
// Shared Lab Photochemistry Helpers (Exact Identity at pushPullStops == 0.0)
// -----------------------------------------------------------------------------
// Differential per-stratum developer bath speed boost (in stops):
// Fast (s=0) & Med (s=1) gain +0.72 * p stops while Slow (s=2) gains +0.35 * p stops.
float pushPullStratumStops(int s, float p) {
    return (s == 2) ? (0.35 * p) : (0.72 * p);
}

// Depth-coupled per-layer developer contrast kinetics (color crossover):
// Extended or shortened development acts unevenly across the tri-pack emulsion layers
// (Red/C vs Green/M vs Blue/Y), pivoting shadow/highlight color balance cool-to-warm on push
// and warm-to-cool on pull rather than a flat white-balance shift. Exact identity at p == 0 or B&W.
float pushPullLayerGammaStops(int layerIdx, float p, bool isMono, bool isSlide) {
    if (isMono || abs(p) <= 1e-5) {
        return p;
    }
    float spread = isSlide ? 0.10 : 0.22;
    float scale = (layerIdx == 0) ? (1.0 + spread) : ((layerIdx == 2) ? (1.0 - spread) : 1.0);
    return p * scale;
}

// Per-layer spontaneous chemical base-fog probability on Push (p > 0):
// Overdevelopment raises Green/Blue layer fog faster than Red, giving pushed color negatives
// authentic subtle cool/greenish deep shadows. Exact identity at p <= 0, slide, or B&W.
float pushPullLayerFogProb(int layerIdx, float baseFogProb, float p, bool isMono, bool isSlide) {
    if (p <= 0.0) {
        return clamp(baseFogProb, 0.0, 0.25);
    }
    float fogMult = exp2(0.45 * p);
    if (!isMono && !isSlide) {
        float t = clamp(p * 0.5, 0.0, 1.0);
        float layerScale = (layerIdx == 0) ? 0.70 : ((layerIdx == 1) ? 1.32 : 1.12);
        fogMult *= mix(1.0, layerScale, t);
    }
    return clamp(baseFogProb * fogMult, 0.0, 0.25);
}

// Smooth development contrast steepening around mid-density (0.5), preserving chemical fog floor
// above zero while deepening shadows and snapping highlights on push (+p), softening on pull (-p).
float applyPushPullDensityGamma(float dFrac, float p, float fogFloor) {
    if (abs(p) <= 1e-5) {
        return dFrac;
    }
    float gammaScale = clamp(1.0 + 0.14 * p, 0.66, 1.54);
    float fFloor = clamp(fogFloor, 0.0, 0.35);
    float net = clamp((dFrac - fFloor) / max(1.0 - fFloor, 1e-4), 0.0, 1.0);
    float a = pow(max(net, 1e-6), gammaScale);
    float b = pow(max(1.0 - net, 1e-6), gammaScale);
    float shaped = a / max(a + b, 1e-6);
    float dMaxGain = clamp(1.0 + 0.06 * p, 0.85, 1.22);
    return fFloor + (1.0 - fFloor) * shaped * dMaxGain;
}

// Converts accumulated raw additive Nutting sum into physical optical density via Beer-Lambert
// coupler exhaustion + optional chemical push/pull contrast gamma (exact identity at p == 0.0).
float nuttingToOpticalDensity(
    float nuttingSum, float dMin, float layerDMax, float couplerSat,
    float pushPullStops, float fogFloor) {
    const float kLog10E = 0.4342944819;
    float sat = max(couplerSat, 0.5);
    float dOptRaw = kLog10E * sat * max(nuttingSum, 0.0);
    float satNorm = 1.0 / max(1.0 - exp(-kLog10E * sat), 1e-4);
    float dEffFrac = (1.0 - exp(-dOptRaw)) * satNorm;
    dEffFrac = applyPushPullDensityGamma(dEffFrac, pushPullStops, fogFloor);
    return dMin + layerDMax * dEffFrac;
}

// -----------------------------------------------------------------------------
// Shared Emulsion Physics: H&D Curve & 3x3 DIR Coupler Inhibition
// -----------------------------------------------------------------------------
float evalHdFraction(float logE, float gamma, float logEOffset, float toe, float shoulder) {
    float dx = logE - logEOffset;
    float blend = 1.0 / (1.0 + exp(-2.0 * dx));
    float slopeShape = mix(toe, shoulder, blend);
    float arg = clamp(4.0 * gamma * slopeShape * dx, -30.0, 30.0);
    return 1.0 / (1.0 + exp(-arg));
}

vec3 applyDirCoupling(vec3 densityRaw, FilmStockData stock) {
    vec3 dMin = stock.hdDMin.rgb;
    vec3 delta = max(densityRaw - dMin, vec3(0.0));
    vec3 coupled = vec3(
        dot(stock.dirMatrixRow0.rgb, delta),
        dot(stock.dirMatrixRow1.rgb, delta),
        dot(stock.dirMatrixRow2.rgb, delta)
    );
    return max(dMin, dMin + coupled);
}

// Analytical 3-stratum Nutting/Beer-Lambert H&D response matching Pass 3B Monte Carlo physics
float evalMultiStrataHdChannel(
    float logE,
    float gamma,
    float logEOffset,
    float toe,
    float shoulder,
    bool isSlide,
    vec3 wStrata,
    vec3 logShifts,
    float fogProb,
    float couplerSat,
    float depthAtten,
    float packDepthLog10,
    float pushPullStops,
    float pushPullGammaStops
) {
    const float kLog10E = 0.4342944819;
    const float kLog10Of2 = 0.3010299957;
    float nutting = 0.0;
    for (int s = 0; s < 3; ++s) {
        float pushLog10 = (abs(pushPullStops) > 1e-5)
            ? (pushPullStratumStops(s, pushPullStops) * kLog10Of2)
            : 0.0;
        float sLogE = logE + logShifts[s] + pushLog10 - (depthAtten * float(s) * kLog10E) - packDepthLog10;
        float f = evalHdFraction(sLogE, gamma, logEOffset, toe, shoulder);
        float resp = isSlide ? ((1.0 - fogProb) * (1.0 - f)) : (fogProb + (1.0 - fogProb) * f);
        nutting += wStrata[s] * resp;
    }
    float satNorm = 1.0 / max(1.0 - exp(-kLog10E * couplerSat), 1e-4);
    float dFrac = (1.0 - exp(-kLog10E * couplerSat * nutting)) * satNorm;
    float fogFloor = isSlide ? 0.0 : ((1.0 - exp(-kLog10E * couplerSat * fogProb)) * satNorm);
    return applyPushPullDensityGamma(dFrac, pushPullGammaStops, fogFloor);
}

// Returns pre-DIR analytical dye-forming fraction in [0, 1+] for both negative and slide stocks
vec3 evalHybridRawFraction(vec3 exposureAcescg, FilmStockData stock) {
    bool isMono = stock.stockMeta.y > 0.5;
    bool isSlide = stock.stockMeta.z > 0.5;
    const float invLn10 = 0.4342944819;

    float pushPull = clamp(stock.labChemistry.x, -2.0, 3.0);

    vec3 wStrata = max(stock.mcStrataWeights.xyz, vec3(0.05));
    wStrata /= (wStrata.x + wStrata.y + wStrata.z);
    float baseFogProb = stock.mcStrataWeights.w;
    vec3 logShifts = stock.mcStrataLogSpeed.xyz;
    float couplerSat = max(stock.mcStrataRadius.w, 0.5);
    float depthAtten = max(stock.dirSpatialParams.w, 0.0);

    if (isMono) {
        float fogProb = pushPullLayerFogProb(0, baseFogProb, pushPull, true, isSlide);
        float eMono = max(dot(max(exposureAcescg, vec3(0.0)), stock.bwSpectralWeights.rgb), 1e-6);
        float logE = log(eMono) * invLn10;
        float dFrac = evalMultiStrataHdChannel(
            logE, stock.hdGamma.x, stock.hdLogEOffset.x, stock.hdToe.x, stock.hdShoulder.x,
            isSlide, wStrata, logShifts, fogProb, couplerSat, depthAtten, 0.0, pushPull, pushPull);
        return vec3(dFrac);
    }

    vec3 eSafe = max(exposureAcescg, vec3(1e-6));
    vec3 logE = log(eSafe) * invLn10;
    float packStep = depthAtten * 0.35 * invLn10;
    float fogR = pushPullLayerFogProb(0, baseFogProb, pushPull, false, isSlide);
    float fogG = pushPullLayerFogProb(1, baseFogProb, pushPull, false, isSlide);
    float fogB = pushPullLayerFogProb(2, baseFogProb, pushPull, false, isSlide);
    float pGamR = pushPullLayerGammaStops(0, pushPull, false, isSlide);
    float pGamG = pushPullLayerGammaStops(1, pushPull, false, isSlide);
    float pGamB = pushPullLayerGammaStops(2, pushPull, false, isSlide);
    return vec3(
        evalMultiStrataHdChannel(logE.r, stock.hdGamma.r, stock.hdLogEOffset.r, stock.hdToe.r, stock.hdShoulder.r,
                                 isSlide, wStrata, logShifts, fogR, couplerSat, depthAtten, 2.0 * packStep, pushPull, pGamR),
        evalMultiStrataHdChannel(logE.g, stock.hdGamma.g, stock.hdLogEOffset.g, stock.hdToe.g, stock.hdShoulder.g,
                                 isSlide, wStrata, logShifts, fogG, couplerSat, depthAtten, 1.0 * packStep, pushPull, pGamG),
        evalMultiStrataHdChannel(logE.b, stock.hdGamma.b, stock.hdLogEOffset.b, stock.hdToe.b, stock.hdShoulder.b,
                                 isSlide, wStrata, logShifts, fogB, couplerSat, depthAtten, 0.0, pushPull, pGamB)
    );
}

vec3 evalHybridDensityDeterministic(vec3 exposureAcescg, FilmStockData stock) {
    vec3 resp = evalHybridRawFraction(exposureAcescg, stock);
    vec3 dRaw = stock.hdDMin.rgb + (stock.hdDMax.rgb - stock.hdDMin.rgb) * resp;
    return applyDirCoupling(dRaw, stock);
}

// -----------------------------------------------------------------------------
// Shared Print / Scanner Transform & Color Space Conversions
// -----------------------------------------------------------------------------
vec3 acescgToDisplayP3(vec3 c) {
    return vec3(
         1.379215 * c.r - 0.308864 * c.g - 0.070350 * c.b,
        -0.069336 * c.r + 1.082297 * c.g - 0.012962 * c.b,
        -0.002158 * c.r - 0.045460 * c.g + 1.047618 * c.b
    );
}

vec3 acescgToSrgb(vec3 c) {
    return vec3(
         1.705051 * c.r - 0.621792 * c.g - 0.083259 * c.b,
        -0.130256 * c.r + 1.140805 * c.g - 0.010548 * c.b,
        -0.024003 * c.r - 0.128969 * c.g + 1.152972 * c.b
    );
}

vec3 srgbToAcescg(vec3 c) {
    return vec3(
        0.613097 * c.r + 0.339523 * c.g + 0.047379 * c.b,
        0.070194 * c.r + 0.916354 * c.g + 0.013452 * c.b,
        0.020616 * c.r + 0.109570 * c.g + 0.869815 * c.b
    );
}

// Smooth ACES-style soft gamut compression for out-of-gamut negative channels
vec3 softGamutMap(vec3 rgb) {
    float luma = max(dot(rgb, vec3(0.2126, 0.7152, 0.0722)), 0.0);
    float minC = min(rgb.r, min(rgb.g, rgb.b));
    if (minC < 0.0 && luma > 1e-5) {
        float t = luma / (luma - minC);
        // Compress slightly softer than hard boundary to preserve chroma gradients
        float k = mix(t, t * 0.96, clamp(-minC / (luma + 0.1), 0.0, 1.0));
        rgb = mix(vec3(luma), rgb, clamp(k, 0.0, 1.0));
    }
    // Soft highlight shoulder compression above 1.0
    vec3 pos = max(rgb, vec3(0.0));
    vec3 excess = max(pos - vec3(0.95), vec3(0.0));
    vec3 rolled = vec3(0.95) + 0.05 * (excess / (excess + vec3(0.05)));
    return clamp(mix(pos, rolled, step(vec3(0.95), pos)), 0.0, 1.0);
}

float srgbOetfChannel(float x) {
    x = clamp(x, 0.0, 1.0);
    return (x <= 0.0031308) ? (12.92 * x) : (1.055 * pow(x, 1.0 / 2.4) - 0.055);
}

vec3 srgbOetf(vec3 c) {
    return vec3(srgbOetfChannel(c.r), srgbOetfChannel(c.g), srgbOetfChannel(c.b));
}

float srgbEotfChannel(float x) {
    x = clamp(x, 0.0, 1.0);
    return (x <= 0.04045) ? (x / 12.92) : pow((x + 0.055) / 1.055, 2.4);
}

vec3 srgbEotf(vec3 c) {
    return vec3(srgbEotfChannel(c.r), srgbEotfChannel(c.g), srgbEotfChannel(c.b));
}

// Applies AgX-style spectral inset before highlight shoulder to attenuate high-exposure chromaticity
vec3 applyAgxHighlightInset(vec3 v, bool isMono, bool isSlide) {
    if (isMono) {
        return v;
    }
    float vMean = dot(v, vec3(0.28, 0.56, 0.16));
    float hiWeight = smoothstep(0.05, 1.35, vMean) * (isSlide ? 0.24 : 0.34);
    vec3 insetV = vec3(
        0.84 * v.r + 0.11 * v.g + 0.05 * v.b,
        0.06 * v.r + 0.86 * v.g + 0.08 * v.b,
        0.04 * v.r + 0.09 * v.g + 0.87 * v.b
    );
    return mix(v, insetV, hiWeight);
}

// Evaluates developed emulsion density through paper print / slide projection curve -> Linear ACEScg
vec3 evalPrintLinearAcescg(vec3 density, FilmStockData stock, bool pureAnalogEnlarger, vec3 enlargerCmy) {
    bool isMono = stock.stockMeta.y > 0.5;
    bool isSlide = stock.stockMeta.z > 0.5;

    vec3 dMid = 0.5 * (stock.hdDMin.rgb + stock.hdDMax.rgb);
    float printGamma = stock.printCurveParams.x;
    float printExp = stock.printCurveParams.y;
    float beta = clamp(stock.labChemistry.y, 0.0, 1.0);
    float blackPtCtrl = clamp(stock.labChemistry.z, -0.5, 1.0);

    // Compute exact per-channel unexposed reference density (D_min + base/fog, DIR-coupled) so
    // unexposed night shadows anchor cleanly to 0.0 (Noritsu/Frontier D-min auto-zero) instead of
    // sitting in a lifted grey veil.
    const float kLog10E = 0.4342944819;
    float pushPull = clamp(stock.labChemistry.x, -2.0, 3.0);
    float baseFog = clamp(stock.mcStrataWeights.w, 0.0, 0.25);
    float couplerSat = max(stock.mcStrataRadius.w, 0.5);
    float satNorm = 1.0 / max(1.0 - exp(-kLog10E * couplerSat), 1e-4);

    vec3 dBaseRaw;
    if (isSlide) {
        float unexpFrac = (1.0 - exp(-kLog10E * couplerSat * (1.0 - baseFog))) * satNorm;
        dBaseRaw = stock.hdDMin.rgb + (stock.hdDMax.rgb - stock.hdDMin.rgb) * vec3(unexpFrac);
    } else {
        float baseFogFrac = (1.0 - exp(-kLog10E * couplerSat * baseFog)) * satNorm;
        vec3 fogFrac = vec3(baseFogFrac);
        if (pushPull > 1e-5) {
            if (isMono) {
                float fogP = pushPullLayerFogProb(0, baseFog, pushPull, true, false);
                float fM = (1.0 - exp(-kLog10E * couplerSat * fogP)) * satNorm;
                fogFrac = vec3(mix(baseFogFrac, fM, 0.85));
            } else {
                float fR = (1.0 - exp(-kLog10E * couplerSat * pushPullLayerFogProb(0, baseFog, pushPull, false, false))) * satNorm;
                float fG = (1.0 - exp(-kLog10E * couplerSat * pushPullLayerFogProb(1, baseFog, pushPull, false, false))) * satNorm;
                float fB = (1.0 - exp(-kLog10E * couplerSat * pushPullLayerFogProb(2, baseFog, pushPull, false, false))) * satNorm;
                fogFrac = mix(vec3(baseFogFrac), vec3(fR, fG, fB), 0.85);
            }
        }
        dBaseRaw = stock.hdDMin.rgb + (stock.hdDMax.rgb - stock.hdDMin.rgb) * fogFrac;
    }
    vec3 dBase = applyDirCoupling(dBaseRaw, stock);

    // Physical Bleach Bypass (Skip Bleach): retained opaque metallic silver stays embedded in color
    // emulsion alongside C/M/Y dyes (exact bit-for-bit no-op at bleachBypass == 0.0 or B&W stocks).
    if (!isMono && beta > 1e-5) {
        float dAgMid = dot(max(dMid - stock.hdDMin.rgb, vec3(0.0)), vec3(0.27, 0.58, 0.15));

        vec3 dNet = max(density - stock.hdDMin.rgb, vec3(0.0));
        float dAg = dot(dNet, vec3(0.27, 0.58, 0.15));
        vec3 dNeutralAg = stock.hdDMin.rgb + vec3(dAg);
        density = max(stock.hdDMin.rgb, mix(density, dNeutralAg, beta * 0.46) + vec3(beta * 0.52 * (dAg - dAgMid)));

        vec3 dBaseNet = max(dBase - stock.hdDMin.rgb, vec3(0.0));
        float dBaseAg = dot(dBaseNet, vec3(0.27, 0.58, 0.15));
        vec3 dBaseNeutralAg = stock.hdDMin.rgb + vec3(dBaseAg);
        dBase = max(stock.hdDMin.rgb, mix(dBase, dBaseNeutralAg, beta * 0.46) + vec3(beta * 0.52 * (dBaseAg - dAgMid)));
    }

    vec3 signedDelta = isSlide ? -(density - dMid) : (density - dMid);
    vec3 signedBase  = isSlide ? -(dBase - dMid)   : (dBase - dMid);
    vec3 v     = signedDelta * printGamma + vec3(printExp);
    vec3 vBase = signedBase  * printGamma + vec3(printExp);

    if (pureAnalogEnlarger && !isMono) {
        // True subtractive dichroic CMY enlarger filtration in print-light space:
        // +C cuts Red (cooler/cyan print), +M cuts Green (magenta print), +Y cuts Blue (warmer/yellow print).
        v     -= enlargerCmy * 0.65;
        vBase -= enlargerCmy * 0.65;
    }

    v     = applyAgxHighlightInset(v, isMono, isSlide);
    vBase = applyAgxHighlightInset(vBase, isMono, isSlide);

    // Filmic paper reflectance S-curve, zero-anchored to D_min + fog (raw0 -> 0.0)
    vec3 p10     = pow(vec3(10.0), clamp(v,     vec3(-4.0), vec3(4.0)));
    vec3 p10Base = pow(vec3(10.0), clamp(vBase, vec3(-4.0), vec3(4.0)));
    vec3 raw     = p10     / (p10     + vec3(3.65));
    vec3 raw0    = p10Base / (p10Base + vec3(3.65));
    vec3 lin     = max((raw - raw0) / max(vec3(1.0) - raw0, vec3(1e-4)), vec3(0.0));

    // Photographic paper shadow-toe roll-off + user Black Point dial [-0.5 .. +1.0]:
    // At blackPtCtrl == 0.0 (k = 0.014 neg / 0.005 slide), deep-toe rectified read noise rolls
    // smoothly into pure 0.0 black (eliminating lifted green-tinted night shadow veils) while
    // leaving daylight -2EV..+2EV tones open. Positive values tighten blacks; negative lifts matte.
    float baseK = isSlide ? 0.005 : 0.014;
    float k = (blackPtCtrl >= 0.0)
        ? (baseK + blackPtCtrl * (isSlide ? 0.025 : 0.060))
        : max(baseK * (1.0 + 1.5 * blackPtCtrl), 0.001);
    lin = (lin * lin) / max(lin + vec3(k), vec3(1e-6)) * (1.0 + k);
    if (blackPtCtrl < -1e-5) {
        float matteLift = (-blackPtCtrl * 2.0) * (isSlide ? 0.005 : 0.010);
        lin = matteLift + (1.0 - matteLift) * lin;
    }

    if (isMono) {
        float lum = lin.g;
        float warm = stock.bwSpectralWeights.w;
        return max(vec3(lum * (1.0 + warm), lum, lum * (1.0 - warm * 1.2)), vec3(0.0));
    }

    // Stock-specific subtractive dye color separation (RA-4 / Kodak 2383 / E-6 spectral response)
    vec3 graded = vec3(
        dot(stock.dyeMatrixRow0.rgb, lin),
        dot(stock.dyeMatrixRow1.rgb, lin),
        dot(stock.dyeMatrixRow2.rgb, lin)
    );
    graded = max(graded, vec3(0.0));

    // Gentle highlight path-to-white purity recovery (keeps crisp creamy highlights without muddiness)
    float lum = dot(graded, vec3(0.2722287, 0.6740818, 0.0536895));
    float hlDesat = smoothstep(0.62, 1.05, lum) * (isSlide ? 0.16 : 0.28);
    // Warm ivory paper-white highlight roll for C-41 negatives vs cool crisp white for E-6 slide
    vec3 paperWhite = isSlide ? vec3(0.99, 1.00, 1.01) : vec3(1.015, 1.002, 0.975);
    graded = mix(graded, vec3(lum) * paperWhite, hlDesat);

    return max(graded, vec3(0.0));
}

uint packRgba8(vec3 rgb01) {
    uvec3 c = uvec3(clamp(round(rgb01 * 255.0), 0.0, 255.0));
    return c.r | (c.g << 8u) | (c.b << 16u) | (0xFFu << 24u);
}

#endif // AGX_COMMON_UBO_GLSL

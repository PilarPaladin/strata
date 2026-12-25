#include <agx/stock_types.h>

#include <algorithm>
#include <array>
#include <cctype>
#include <cmath>
#include <string>

namespace agx {

namespace {

std::string toLowerCopy(const char* s) {
    if (!s) return {};
    std::string out;
    for (const char* p = s; *p != '\0'; ++p) {
        out.push_back(static_cast<char>(std::tolower(static_cast<unsigned char>(*p))));
    }
    return out;
}

// Physical emulsion presets for all 6 film stocks.
// Analytical H&D parameters are pre-aligned with the Monte Carlo log-normal crystal
// distribution (latent threshold k >= 4 photons, E[r^2] = exp(2*mu + 2*sigma^2))
// and can be further refined via `tools/film-cli --calibrate-stock <name>`.
const std::array<FilmStockInfo, static_cast<size_t>(StockId::COUNT)> kFilmStocks = {{
    // -------------------------------------------------------------------------
    // 0: Kodak Portra 400 — Daylight 5500K, wide-latitude portrait color negative
    // -------------------------------------------------------------------------
    FilmStockInfo{
        StockId::PORTRA_400,
        "portra400",
        "Portra 400",
        "Daylight 5500K · Fine T-Grain Portrait Negative",
        5500.0f,
        false,
        false,
        400u,
        16'000'000'000ULL, // Portra 400: 16.00B 35mm full-frame 3-layer baseline
        FilmStockUBO{
            /* stockMeta         */ {5500.0f, 0.0f, 0.0f, 400.0f},
            /* halationParams    */ {1.15f, 0.22f, 0.0038f, 0.020f},
            /* halationTint      */ {0.98f, 0.36f, 0.08f, 0.42f},
            /* hdDMin            */ {0.14f, 0.15f, 0.16f, 0.0f},
            /* hdDMax            */ {2.0720f, 2.0920f, 2.0360f, 0.0f},
            /* hdGamma           */ {1.0080f, 1.0460f, 1.0360f, -0.7447f},
            /* hdLogEOffset      */ {-0.8100f, -0.7920f, -0.7800f, 0.0f},
            /* hdToe             */ {1.2380f, 1.1880f, 1.2060f, 0.0f},
            /* hdShoulder        */ {0.9180f, 0.9020f, 0.8560f, 0.0f},
            /* dirMatrixRow0     */ {1.08f, -0.05f, -0.02f, 0.0f},
            /* dirMatrixRow1     */ {-0.04f, 1.07f, -0.03f, 0.0f},
            /* dirMatrixRow2     */ {-0.02f, -0.04f, 1.06f, 0.0f},
            /* grainParams       */ {0.00050f, 0.036f, 0.45f, 0.48f},
            /* mcCrystalParams   */ {432.0f, -0.94f, 0.36f, 4.0f},
            /* mcSensitivity     */ {13.5f, 13.0f, 12.5f, 1.05f},
            /* mcLayerDMax       */ {1.94f, 1.95f, 1.88f, 1.0f},
            /* printCurveParams  */ {1.46f, -0.24f, 0.008f, 0.24f},
            /* dyeMatrixRow0     */ {1.06f, -0.02f, -0.04f, 0.0f},
            /* dyeMatrixRow1     */ {0.03f, 0.96f,  0.01f, 0.0f},
            /* dyeMatrixRow2     */ {-0.02f, 0.05f, 0.94f, 0.0f},
            /* bwSpectralWeights */ {0.26f, 0.56f, 0.18f, 0.0f},
            /* mcStrataWeights   */ {0.24f, 0.44f, 0.32f, 0.006f},
            /* mcStrataLogSpeed  */ {0.72f, 0.00f, -0.78f, 2.0f},
            /* mcStrataRadius    */ {-0.76f, -0.94f, -1.16f, 2.80f},
            /* dirSpatialParams  */ {0.00080f, 0.11f, 0.85f, 0.18f},
            /* labChemistry      */ {0.0f, 0.0f, 0.0f, 0.0f},
        }
    },

    // -------------------------------------------------------------------------
    // 1: CineStill 800T — Tungsten 3200K, remjet-free high-halation cinema negative
    // -------------------------------------------------------------------------
    FilmStockInfo{
        StockId::CINESTILL_800T,
        "cinestill800t",
        "CineStill 800T",
        "Tungsten 3200K · Remjet-Free Halation Negative",
        3200.0f,
        false,
        false,
        800u,
        10'448'979'592ULL, // CineStill 800T: (256/392) * 16B = 10.45B
        FilmStockUBO{
            /* stockMeta         */ {3200.0f, 0.0f, 0.0f, 800.0f},
            /* halationParams    */ {1.08f, 1.05f, 0.0052f, 0.032f},
            /* halationTint      */ {1.00f, 0.20f, 0.03f, 0.62f},
            /* hdDMin            */ {0.16f, 0.17f, 0.18f, 0.0f},
            /* hdDMax            */ {2.1920f, 2.2080f, 2.2520f, 0.0f},
            /* hdGamma           */ {1.0520f, 0.8880f, 1.1360f, -0.7447f},
            /* hdLogEOffset      */ {-0.8320f, -0.8040f, -0.8000f, 0.0f},
            /* hdToe             */ {1.1200f, 1.2520f, 1.0620f, 0.0f},
            /* hdShoulder        */ {0.9880f, 1.2360f, 0.8240f, 0.0f},
            /* dirMatrixRow0     */ {1.12f, -0.07f, -0.03f, 0.0f},
            /* dirMatrixRow1     */ {-0.05f, 1.10f, -0.05f, 0.0f},
            /* dirMatrixRow2     */ {-0.03f, -0.06f, 1.11f, 0.0f},
            /* grainParams       */ {0.00070f, 0.056f, 0.55f, 0.55f},
            /* mcCrystalParams   */ {272.0f, -0.86f, 0.36f, 4.0f},
            /* mcSensitivity     */ {14.5f, 13.8f, 13.2f, 0.98f},
            /* mcLayerDMax       */ {2.04f, 2.05f, 2.08f, 1.0f},
            /* printCurveParams  */ {1.58f, -0.44f, 0.006f, 0.18f},
            /* dyeMatrixRow0     */ {1.08f, -0.05f, -0.03f, 0.0f},
            /* dyeMatrixRow1     */ {-0.03f, 1.02f,  0.02f, 0.0f},
            /* dyeMatrixRow2     */ {-0.05f, 0.06f, 1.04f, 0.0f},
            /* bwSpectralWeights */ {0.26f, 0.56f, 0.18f, 0.0f},
            /* mcStrataWeights   */ {0.28f, 0.44f, 0.28f, 0.008f},
            /* mcStrataLogSpeed  */ {0.68f, 0.00f, -0.74f, 2.0f},
            /* mcStrataRadius    */ {-0.70f, -0.86f, -1.06f, 2.90f},
            /* dirSpatialParams  */ {0.00085f, 0.13f, 0.90f, 0.20f},
            /* labChemistry      */ {0.0f, 0.0f, 0.0f, 0.0f},
        }
    },

    // -------------------------------------------------------------------------
    // 2: Kodak Tri-X 400 — Classic panchromatic B&W cubic silver halide negative
    // -------------------------------------------------------------------------
    FilmStockInfo{
        StockId::TRIX_400,
        "trix400",
        "Tri-X 400",
        "Daylight 5500K · Panchromatic Silver B&W",
        5500.0f,
        true,
        false,
        400u,
        9'142'857'143ULL,  // Tri-X 400 (1 mono layer): 672/(392*3) * 16B = 9.14B
        FilmStockUBO{
            /* stockMeta         */ {5500.0f, 1.0f, 0.0f, 400.0f},
            /* halationParams    */ {1.15f, 0.24f, 0.0042f, 0.022f},
            /* halationTint      */ {0.88f, 0.88f, 0.88f, 0.44f},
            /* hdDMin            */ {0.14f, 0.14f, 0.14f, 0.0f},
            /* hdDMax            */ {2.2720f, 2.2720f, 2.2720f, 0.0f},
            /* hdGamma           */ {1.0480f, 1.0480f, 1.0480f, -0.7447f},
            /* hdLogEOffset      */ {-0.7660f, -0.7660f, -0.7660f, 0.0f},
            /* hdToe             */ {0.9400f, 0.9400f, 0.9400f, 0.0f},
            /* hdShoulder        */ {0.9620f, 0.9620f, 0.9620f, 0.0f},
            /* dirMatrixRow0     */ {1.00f, 0.00f, 0.00f, 0.0f},
            /* dirMatrixRow1     */ {0.00f, 1.00f, 0.00f, 0.0f},
            /* dirMatrixRow2     */ {0.00f, 0.00f, 1.00f, 0.0f},
            /* grainParams       */ {0.00064f, 0.064f, 0.60f, 0.00f},
            /* mcCrystalParams   */ {736.0f, -0.88f, 0.28f, 4.0f},
            /* mcSensitivity     */ {10.5f, 10.5f, 10.5f, 0.88f},
            /* mcLayerDMax       */ {2.14f, 2.14f, 2.14f, 1.0f},
            /* printCurveParams  */ {1.68f, -0.47f, 0.004f, 0.14f},
            /* dyeMatrixRow0     */ {1.00f, 0.00f, 0.00f, 0.0f},
            /* dyeMatrixRow1     */ {0.00f, 1.00f, 0.00f, 0.0f},
            /* dyeMatrixRow2     */ {0.00f, 0.00f, 1.00f, 0.0f},
            /* bwSpectralWeights */ {0.26f, 0.56f, 0.18f, 0.015f},
            /* mcStrataWeights   */ {0.26f, 0.46f, 0.28f, 0.007f},
            /* mcStrataLogSpeed  */ {0.58f, 0.00f, -0.62f, 3.0f},
            /* mcStrataRadius    */ {-0.72f, -0.88f, -1.06f, 2.90f},
            /* dirSpatialParams  */ {0.00075f, 0.16f, 0.00f, 0.16f},
            /* labChemistry      */ {0.0f, 0.0f, 0.0f, 0.0f},
        }
    },

    // -------------------------------------------------------------------------
    // 3: Fujichrome Velvia 50 — Vivid E-6 color reversal slide positive
    // -------------------------------------------------------------------------
    FilmStockInfo{
        StockId::VELVIA_50,
        "velvia50",
        "Velvia 50",
        "Daylight 5500K · E-6 Color Reversal Slide",
        5500.0f,
        false,
        true,
        50u,
        20'897'959'184ULL, // Velvia 50: (512/392) * 16B = 20.90B
        FilmStockUBO{
            /* stockMeta         */ {5500.0f, 0.0f, 1.0f, 50.0f},
            /* halationParams    */ {1.15f, 0.08f, 0.0028f, 0.012f},
            /* halationTint      */ {0.92f, 0.28f, 0.12f, 0.30f},
            /* hdDMin            */ {0.10f, 0.10f, 0.10f, 0.0f},
            /* hdDMax            */ {3.1460f, 3.1960f, 3.1200f, 0.0f},
            /* hdGamma           */ {1.0720f, 1.1360f, 1.0320f, -0.7447f},
            /* hdLogEOffset      */ {-1.0740f, -1.0660f, -1.0560f, 0.0f},
            /* hdToe             */ {0.7040f, 0.6860f, 0.7400f, 0.0f},
            /* hdShoulder        */ {1.9040f, 1.7800f, 1.9560f, 0.0f},
            /* dirMatrixRow0     */ {1.22f, -0.11f, -0.06f, 0.0f},
            /* dirMatrixRow1     */ {-0.08f, 1.24f, -0.10f, 0.0f},
            /* dirMatrixRow2     */ {-0.06f, -0.10f, 1.20f, 0.0f},
            /* grainParams       */ {0.00032f, 0.020f, 0.35f, 0.42f},
            /* mcCrystalParams   */ {560.0f, -1.06f, 0.24f, 4.0f},
            /* mcSensitivity     */ {35.0f, 34.5f, 33.5f, 1.18f},
            /* mcLayerDMax       */ {3.05f, 3.10f, 3.02f, 1.0f},
            /* printCurveParams  */ {1.28f, -0.21f, 0.0015f, 0.10f},
            /* dyeMatrixRow0     */ {1.12f, -0.08f, -0.04f, 0.0f},
            /* dyeMatrixRow1     */ {-0.06f, 1.12f, -0.06f, 0.0f},
            /* dyeMatrixRow2     */ {-0.03f, -0.06f, 1.10f, 0.0f},
            /* bwSpectralWeights */ {0.26f, 0.56f, 0.18f, 0.0f},
            /* mcStrataWeights   */ {0.20f, 0.55f, 0.25f, 0.003f},
            /* mcStrataLogSpeed  */ {0.30f, 0.00f, -0.34f, 2.0f},
            /* mcStrataRadius    */ {-0.96f, -1.06f, -1.18f, 3.20f},
            /* dirSpatialParams  */ {0.00065f, 0.15f, 0.95f, 0.15f},
            /* labChemistry      */ {0.0f, 0.0f, 0.0f, 0.0f},
        }
    },

    // -------------------------------------------------------------------------
    // 4: Kodak Gold 200 — Daylight 5500K, warm golden consumer color negative
    // -------------------------------------------------------------------------
    FilmStockInfo{
        StockId::GOLD_200,
        "gold200",
        "Gold 200",
        "Daylight 5500K · Warm Golden Consumer Negative",
        5500.0f,
        false,
        false,
        200u,
        15'673'469'388ULL, // Gold 200: (384/392) * 16B = 15.67B
        FilmStockUBO{
            /* stockMeta         */ {5500.0f, 0.0f, 0.0f, 200.0f},
            /* halationParams    */ {1.15f, 0.30f, 0.0042f, 0.022f},
            /* halationTint      */ {1.00f, 0.44f, 0.06f, 0.46f},
            /* hdDMin            */ {0.15f, 0.15f, 0.14f, 0.0f},
            /* hdDMax            */ {2.1720f, 2.1480f, 2.0760f, 0.0f},
            /* hdGamma           */ {1.1840f, 1.0700f, 0.9080f, -0.7447f},
            /* hdLogEOffset      */ {-0.8360f, -0.8020f, -0.7840f, 0.0f},
            /* hdToe             */ {1.1400f, 1.1380f, 1.4580f, 0.0f},
            /* hdShoulder        */ {0.7460f, 1.0140f, 0.9620f, 0.0f},
            /* dirMatrixRow0     */ {1.14f, -0.07f, -0.03f, 0.0f},
            /* dirMatrixRow1     */ {-0.05f, 1.12f, -0.04f, 0.0f},
            /* dirMatrixRow2     */ {-0.03f, -0.05f, 1.10f, 0.0f},
            /* grainParams       */ {0.00056f, 0.044f, 0.48f, 0.50f},
            /* mcCrystalParams   */ {416.0f, -0.90f, 0.35f, 4.0f},
            /* mcSensitivity     */ {14.5f, 13.8f, 12.8f, 1.00f},
            /* mcLayerDMax       */ {2.03f, 2.01f, 1.94f, 1.0f},
            /* printCurveParams  */ {1.54f, -0.33f, 0.007f, 0.20f},
            /* dyeMatrixRow0     */ {1.10f, -0.03f, -0.06f, 0.0f},
            /* dyeMatrixRow1     */ {0.04f, 0.99f, -0.03f, 0.0f},
            /* dyeMatrixRow2     */ {-0.03f, 0.03f, 0.90f, 0.0f},
            /* bwSpectralWeights */ {0.26f, 0.56f, 0.18f, 0.0f},
            /* mcStrataWeights   */ {0.24f, 0.46f, 0.30f, 0.006f},
            /* mcStrataLogSpeed  */ {0.64f, 0.00f, -0.68f, 2.0f},
            /* mcStrataRadius    */ {-0.74f, -0.90f, -1.10f, 2.90f},
            /* dirSpatialParams  */ {0.00080f, 0.12f, 0.88f, 0.18f},
            /* labChemistry      */ {0.0f, 0.0f, 0.0f, 0.0f},
        }
    },

    // -------------------------------------------------------------------------
    // 5: Fujifilm Superia X-TRA 400 — Daylight 5500K, punchy 90s consumer C-41
    //    Grittier 400-speed grain than Portra 400, punchier midtone contrast,
    //    cool green-cyan cast in underexposed shadows (true black E=0 anchored
    //    to 0.0), and slightly warm/rosy skin tones under flash / mid-highlights.
    // -------------------------------------------------------------------------
    FilmStockInfo{
        StockId::SUPERIA_400,
        "superia_400",
        "Superia X-TRA 400",
        "Daylight 5500K · Punchy 90s Consumer C-41",
        5500.0f,
        false,
        false,
        400u,
        12'081'632'653ULL, // Superia X-TRA 400: (296/392) * 16B = 12.08B (~320/L on 12.5 MP)
        FilmStockUBO{
            /* stockMeta         */ {5500.0f, 0.0f, 0.0f, 400.0f},
            /* halationParams    */ {1.14f, 0.26f, 0.0040f, 0.021f},
            /* halationTint      */ {0.98f, 0.34f, 0.07f, 0.44f},
            /* hdDMin            */ {0.15f, 0.15f, 0.15f, 0.0f},
            /* hdDMax            */ {2.1700f, 2.1100f, 2.1140f, 0.0f},
            /* hdGamma           */ {1.1080f, 1.0500f, 1.0320f, -0.7447f},
            /* hdLogEOffset      */ {-0.8100f, -0.8120f, -0.8030f, 0.0f},
            /* hdToe             */ {0.9880f, 1.1620f, 1.2220f, 0.0f},
            /* hdShoulder        */ {1.0040f, 0.9080f, 0.8360f, 0.0f},
            /* dirMatrixRow0     */ {1.14f, -0.07f, -0.03f, 0.0f},
            /* dirMatrixRow1     */ {-0.04f, 1.13f, -0.05f, 0.0f},
            /* dirMatrixRow2     */ {-0.03f, -0.06f, 1.11f, 0.0f},
            /* grainParams       */ {0.00062f, 0.052f, 0.52f, 0.54f},
            /* mcCrystalParams   */ {320.0f, -0.87f, 0.37f, 4.0f},
            /* mcSensitivity     */ {13.6f, 13.3f, 12.7f, 1.00f},
            /* mcLayerDMax       */ {2.03f, 1.97f, 1.97f, 1.0f},
            /* printCurveParams  */ {1.60f, -0.52f, 0.006f, 0.18f},
            /* dyeMatrixRow0     */ {1.10f, -0.05f, -0.03f, 0.0f},
            /* dyeMatrixRow1     */ {-0.02f, 1.02f, -0.01f, 0.0f},
            /* dyeMatrixRow2     */ { 0.01f,  0.03f,  0.98f, 0.0f},
            /* bwSpectralWeights */ {0.26f, 0.56f, 0.18f, 0.0f},
            /* mcStrataWeights   */ {0.27f, 0.45f, 0.28f, 0.007f},
            /* mcStrataLogSpeed  */ {0.64f, 0.00f, -0.70f, 2.0f},
            /* mcStrataRadius    */ {-0.71f, -0.87f, -1.07f, 2.95f},
            /* dirSpatialParams  */ {0.00082f, 0.13f, 0.90f, 0.19f},
            /* labChemistry      */ {0.0f, 0.0f, 0.0f, 0.0f},
        }
    },
}};

} // namespace

const FilmStockInfo& getFilmStockInfo(StockId id) {
    const uint32_t idx = static_cast<uint32_t>(id);
    if (idx < static_cast<uint32_t>(StockId::COUNT)) {
        return kFilmStocks[idx];
    }
    return kFilmStocks[0];
}

const FilmStockUBO& getFilmStockUbo(StockId id) {
    return getFilmStockInfo(id).ubo;
}

uint64_t getStockTargetFullFrameCrystals(StockId id) {
    return getFilmStockInfo(id).targetFullFrameCrystals;
}

uint32_t computeDynamicCrystalsPerLayer(StockId id, uint32_t fullFrameWidth, uint32_t fullFrameHeight) {
    const FilmStockInfo& info = getFilmStockInfo(id);
    const uint64_t fullFramePixels =
        std::max<uint64_t>(1ULL, static_cast<uint64_t>(fullFrameWidth) * static_cast<uint64_t>(fullFrameHeight));
    const uint64_t layerCount = info.isMonochrome ? 1ULL : 3ULL;
    const double rawPerLayer =
        static_cast<double>(info.targetFullFrameCrystals) /
        (static_cast<double>(fullFramePixels) * static_cast<double>(layerCount));
    const long long rounded16 = std::llround(rawPerLayer / 16.0) * 16LL;
    return static_cast<uint32_t>(std::clamp<long long>(rounded16, 64LL, 1536LL));
}

const char* stockIdToString(StockId id) {
    return getFilmStockInfo(id).idName;
}

bool stockIdFromString(const char* name, StockId& outId) {
    const std::string key = toLowerCopy(name);
    if (key == "portra400" || key == "portra_400" || key == "portra" || key == "0") {
        outId = StockId::PORTRA_400;
        return true;
    }
    if (key == "cinestill800t" || key == "cinestill_800t" || key == "800t" || key == "cinestill" || key == "1") {
        outId = StockId::CINESTILL_800T;
        return true;
    }
    if (key == "trix400" || key == "trix_400" || key == "trix" || key == "tri-x" || key == "2") {
        outId = StockId::TRIX_400;
        return true;
    }
    if (key == "velvia50" || key == "velvia_50" || key == "velvia" || key == "3") {
        outId = StockId::VELVIA_50;
        return true;
    }
    if (key == "gold200" || key == "gold_200" || key == "gold" || key == "4") {
        outId = StockId::GOLD_200;
        return true;
    }
    if (key == "superia400" || key == "superia_400" || key == "superia" ||
        key == "xtra400" || key == "superia-xtra-400" || key == "5") {
        outId = StockId::SUPERIA_400;
        return true;
    }
    return false;
}

} // namespace agx

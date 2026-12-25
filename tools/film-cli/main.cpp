#include <agx/dng_loader.h>
#include <agx/film_pipeline.h>
#include <agx/stock_types.h>

#include "calibration.h"
#include "image_writer.h"

#include <cmath>
#include <cstdlib>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

namespace {

void printUsage() {
    std::cout
        << "AgX Darkroom Film CLI Harness (Vulkan 1.1+ Compute)\n"
        << "Usage:\n"
        << "  film-cli --input <file.dng> [options] --out <output.png|output.ppm>\n"
        << "  film-cli --synthetic [WxH] [options] --out <output.png>\n"
        << "  film-cli --calibrate-stock <portra400|cinestill800t|trix400|velvia50|gold200|superia_400|all>\n\n"
        << "Options:\n"
        << "  --stock <name>         Film stock (portra400, cinestill800t, trix400, velvia50, gold200, superia_400)\n"
        << "  --mode <hybrid|mc>     Emulsion engine (default: hybrid)\n"
        << "  --wb <assisted|analog> WB routing (default: assisted)\n"
        << "  --xray <stage>         final | raw | lens | halation | density (default: final)\n"
        << "  --dump-xray <prefix>   Dump all X-Ray stages (<prefix>_raw/lens/halation/density/final.png)\n"
        << "  --scale <scale>        proxy | full | roi (default: full)\n"
        << "  --roi <x,y,w,h>        1:1 ROI tile rect (implies --scale roi)\n"
        << "  --target <fmt>         rgba8 | srgb | p010 (default: rgba8)\n"
        << "  --ev <float>           Exposure compensation EV (default: 0.0)\n"
        << "  --halation <float>     Halation strength multiplier (default: 1.0)\n"
        << "  --grain <float>        Grain strength multiplier (default: 1.0)\n"
        << "  --temp <float>         WB Temp shift Kelvin (default: 0.0)\n"
        << "  --tint <float>         WB Tint shift (default: 0.0)\n"
        << "  --enlarger <C,M,Y>     Pure Analog CMY enlarger filtration\n"
        << "  --lens <0..4>          Pass 1.5 patent lens profile (0=Off, 1=Summilux, 2=SuperSpeed, 3=NikkorO, 4=Biogon)\n"
        << "  --stop <f>             Pass 1.5 optical stop f-number (1.4..8.0, default: 2.0)\n"
        << "  --crop <factor>        Non-destructive linear RAW crop factor (1.0=24mm, 1.52=35mm, default: 1.0)\n"
        << "  --aspect <0..3>        Aspect ratio crop (0=Native 4:3, 1=3:2, 2=16:9, 3=1:1, default: 0)\n"
        << "  --preview-max <px>     Optional DISPLAY_RGBA8 max long edge (0=full working res, e.g. 1600)\n"
        << "  --push <stops>         Lab chemical developer push/pull in stops (-2.0..+3.0, default: 0.0)\n"
        << "  --bleach <0..1>        Lab skip-bleach retained metallic silver fraction (0.0..1.0, default: 0.0)\n"
        << "  --date-mode <0..2>     Quartz date stamp mode (0=Off, 1=Capture Date, 2=Retro Custom Year)\n"
        << "  --date-format <0..2>   Quartz date format (0='YY MM DD, 1=MM DD 'YY, 2=DD MM 'YY)\n"
        << "  --date <YYYY-MM-DD>    Quartz date stamp YYYY-MM-DD (default: 1998-01-01)\n"
        << "  --date-rot <deg>       Quartz upright display rotation CW (0, 90, 180, 270)\n"
        << "  --seed <uint>          Monte Carlo / grain PRNG seed (default: 1337)\n"
        << "  --progressive          Use coupled depth+kinetics progressive bath for MC\n"
        << "  --test-progressive-parity  Assert progressive bath vs single-shot adaptive MC RMSE < 0.002\n"
        << "  --test-lens-gates      Verify Lens:Off bypass, flat-gray zero DC shift, and all 4 lenses GPU ms\n"
        << "  --test-v31-gates       Verify FULL_RES progressive bath, Pass3CacheKey NEG/POS/Save, 4 aspects & idle VRAM release\n"
        << "  --test-lab-chemistry   Verify Push/Pull (-1/0/+2) & Bleach Bypass (0/0.5/1.0, Tri-X no-op, Pass3CacheKey hit)\n"
        << "  --test-superia         Verify Superia X-TRA 400 sensitometry (0 EV ~118, E=0 black, shadow green-cyan, Hybrid/MC parity)\n"
        << "  --test-date-stamp      Verify Quartz Date Stamp across Portra/Superia/Tri-X, 4 rotations, ROI, halation & Pass1 immutability\n"
        << "  --print-crystal-table  Print dynamic 16B-anchored crystalsPerLayer & totals across 10/12/12.5 MP\n"
        << "  --microscope <u,v>     Sample 60x60 um 3D Grain Microscope slab at normalized (u,v)\n"
        << "  --bake-lut <file.bin>  Bake 33x33x33 RGBA8 3D viewfinder LUT via Vulkan\n";
}

bool parseRoi(const std::string& s, agx::RoiRect& out) {
    char c1 = 0, c2 = 0, c3 = 0;
    std::istringstream iss(s);
    return static_cast<bool>(iss >> out.x >> c1 >> out.y >> c2 >> out.width >> c3 >> out.height);
}

bool parseVec2(const std::string& s, float& a, float& b) {
    char c1 = 0;
    std::istringstream iss(s);
    return static_cast<bool>(iss >> a >> c1 >> b);
}

bool parseVec3(const std::string& s, float& a, float& b, float& c) {
    char c1 = 0, c2 = 0;
    std::istringstream iss(s);
    return static_cast<bool>(iss >> a >> c1 >> b >> c2 >> c);
}

bool parseSizeWxH(const std::string& s, uint32_t& w, uint32_t& h) {
    char sep = 0;
    std::istringstream iss(s);
    return static_cast<bool>(iss >> w >> sep >> h) && w > 0 && h > 0;
}

bool parseDateYmd(const std::string& s, uint32_t& y, uint32_t& m, uint32_t& d) {
    char c1 = 0, c2 = 0;
    std::istringstream iss(s);
    return static_cast<bool>(iss >> y >> c1 >> m >> c2 >> d) && m >= 1u && m <= 12u && d >= 1u && d <= 31u;
}

bool saveFrameOutput(const std::string& outPath, const agx::FrameOutput& frame) {
    if (frame.target == agx::OutputTarget::EXPORT_P010_P3) {
        std::ofstream f(outPath, std::ios::binary);
        if (!f) return false;
        f.write(reinterpret_cast<const char*>(frame.p010Y.data()),
                static_cast<std::streamsize>(frame.p010Y.size() * sizeof(uint16_t)));
        f.write(reinterpret_cast<const char*>(frame.p010UV.data()),
                static_cast<std::streamsize>(frame.p010UV.size() * sizeof(uint16_t)));
        return f.good();
    }

    const bool isPpm = outPath.size() >= 4 &&
                       outPath.substr(outPath.size() - 4) == ".ppm";

    if (frame.target == agx::OutputTarget::EXPORT_SRGB_RGB8) {
        if (isPpm) {
            return agx::cli::writePpmRgb8(outPath, frame.width, frame.height, frame.rgb8.data());
        }
        return agx::cli::writePngRgba8(outPath, frame.width, frame.height, frame.rgb8.data(), 3u);
    }

    if (isPpm) {
        std::vector<uint8_t> rgb(static_cast<size_t>(frame.width) * frame.height * 3u);
        for (size_t i = 0; i < static_cast<size_t>(frame.width) * frame.height; ++i) {
            rgb[i * 3u + 0u] = frame.rgba8[i * 4u + 0u];
            rgb[i * 3u + 1u] = frame.rgba8[i * 4u + 1u];
            rgb[i * 3u + 2u] = frame.rgba8[i * 4u + 2u];
        }
        return agx::cli::writePpmRgb8(outPath, frame.width, frame.height, rgb.data());
    }
    return agx::cli::writePngRgba8(outPath, frame.width, frame.height, frame.rgba8.data(), 4u);
}

} // namespace

int main(int argc, char** argv) {
    if (argc < 2) {
        printUsage();
        return 0;
    }

    std::string inputPath;
    std::string outPath = "output.png";
    std::string dumpXrayPrefix;
    std::string bakeLutPath;
    std::string calibrateStockArg;
    bool useSynthetic = false;
    bool useProgressive = false;
    bool testProgressiveParity = false;
    bool testLensGates = false;
    bool testV31Gates = false;
    bool testLabChemistry = false;
    bool testSuperia = false;
    bool testDateStamp = false;
    bool printCrystalTable = false;
    bool runMicroscope = false;
    float microscopeU = 0.5f;
    float microscopeV = 0.5f;
    uint32_t synthW = 640u;
    uint32_t synthH = 480u;

    agx::DarkroomParams params{};
    params.renderScale = agx::RenderScale::FULL_RES;

    for (int i = 1; i < argc; ++i) {
        const std::string arg = argv[i];
        auto nextVal = [&](std::string& dst) -> bool {
            if (i + 1 >= argc) return false;
            dst = argv[++i];
            return true;
        };

        if (arg == "--help" || arg == "-h") {
            printUsage();
            return 0;
        } else if (arg == "--input" || arg == "-i") {
            nextVal(inputPath);
        } else if (arg == "--out" || arg == "-o") {
            nextVal(outPath);
        } else if (arg == "--synthetic") {
            useSynthetic = true;
            if (i + 1 < argc && argv[i + 1][0] != '-') {
                uint32_t w = 0, h = 0;
                if (parseSizeWxH(argv[i + 1], w, h)) {
                    synthW = w;
                    synthH = h;
                    ++i;
                }
            }
        } else if (arg == "--calibrate-stock") {
            nextVal(calibrateStockArg);
        } else if (arg == "--stock") {
            std::string v;
            if (nextVal(v) && !agx::stockIdFromString(v.c_str(), params.stock)) {
                std::cerr << "Unknown stock: " << v << "\n";
                return 1;
            }
        } else if (arg == "--mode") {
            std::string v;
            if (nextVal(v)) {
                params.emulsionMode = (v == "mc" || v == "montecarlo" || v == "monte_carlo")
                    ? agx::EmulsionMode::MONTE_CARLO
                    : agx::EmulsionMode::HYBRID;
            }
        } else if (arg == "--wb") {
            std::string v;
            if (nextVal(v)) {
                params.wbMode = (v == "analog" || v == "pure")
                    ? agx::WbMode::PURE_ANALOG_ENLARGER
                    : agx::WbMode::ASSISTED_STOCK_NATIVE;
            }
        } else if (arg == "--xray") {
            std::string v;
            if (nextVal(v)) {
                if (v == "raw") params.xrayStage = agx::XRayStage::PASS1_LINEAR_RAW;
                else if (v == "lens") params.xrayStage = agx::XRayStage::PASS1_5_LENS_OPTICS;
                else if (v == "halation") params.xrayStage = agx::XRayStage::PASS2_HALATION_MAP;
                else if (v == "density") params.xrayStage = agx::XRayStage::PASS3_EMULSION_DENSITY;
                else params.xrayStage = agx::XRayStage::FINAL;
            }
        } else if (arg == "--dump-xray") {
            nextVal(dumpXrayPrefix);
        } else if (arg == "--scale") {
            std::string v;
            if (nextVal(v)) {
                if (v == "proxy") params.renderScale = agx::RenderScale::PROXY_2MP;
                else if (v == "roi") params.renderScale = agx::RenderScale::ROI_TILE_1TO1;
                else params.renderScale = agx::RenderScale::FULL_RES;
            }
        } else if (arg == "--roi") {
            std::string v;
            if (nextVal(v) && parseRoi(v, params.roi)) {
                params.renderScale = agx::RenderScale::ROI_TILE_1TO1;
            }
        } else if (arg == "--target") {
            std::string v;
            if (nextVal(v)) {
                if (v == "p010") params.outputTarget = agx::OutputTarget::EXPORT_P010_P3;
                else if (v == "srgb") params.outputTarget = agx::OutputTarget::EXPORT_SRGB_RGB8;
                else params.outputTarget = agx::OutputTarget::DISPLAY_RGBA8;
            }
        } else if (arg == "--ev") {
            std::string v;
            if (nextVal(v)) params.exposureEv = std::stof(v);
        } else if (arg == "--halation") {
            std::string v;
            if (nextVal(v)) params.halationStrength = std::stof(v);
        } else if (arg == "--grain") {
            std::string v;
            if (nextVal(v)) params.grainStrength = std::stof(v);
        } else if (arg == "--temp") {
            std::string v;
            if (nextVal(v)) params.tempShiftK = std::stof(v);
        } else if (arg == "--tint") {
            std::string v;
            if (nextVal(v)) params.tintShift = std::stof(v);
        } else if (arg == "--enlarger") {
            std::string v;
            if (nextVal(v)) parseVec3(v, params.enlargerC, params.enlargerM, params.enlargerY);
        } else if (arg == "--lens") {
            std::string v;
            if (nextVal(v)) params.lensProfileId = static_cast<uint32_t>(std::stoul(v));
        } else if (arg == "--stop") {
            std::string v;
            if (nextVal(v)) params.opticalStopF = std::stof(v);
        } else if (arg == "--crop") {
            std::string v;
            if (nextVal(v)) params.cropFactor = std::stof(v);
        } else if (arg == "--aspect") {
            std::string v;
            if (nextVal(v)) params.aspectRatioMode = static_cast<uint32_t>(std::stoul(v));
        } else if (arg == "--preview-max") {
            std::string v;
            if (nextVal(v)) params.previewMaxLongEdge = static_cast<uint32_t>(std::stoul(v));
        } else if (arg == "--push") {
            std::string v;
            if (nextVal(v)) params.pushPullStops = std::stof(v);
        } else if (arg == "--bleach") {
            std::string v;
            if (nextVal(v)) params.bleachBypass = std::stof(v);
        } else if (arg == "--black-point") {
            std::string v;
            if (nextVal(v)) params.blackPoint = std::stof(v);
        } else if (arg == "--date-mode") {
            std::string v;
            if (nextVal(v)) params.dateStampMode = static_cast<uint32_t>(std::stoul(v));
        } else if (arg == "--date-format") {
            std::string v;
            if (nextVal(v)) params.dateStampFormat = static_cast<uint32_t>(std::stoul(v));
        } else if (arg == "--date") {
            std::string v;
            if (nextVal(v)) parseDateYmd(v, params.dateStampYear, params.dateStampMonth, params.dateStampDay);
        } else if (arg == "--date-rot") {
            std::string v;
            if (nextVal(v)) params.dateStampRotationDeg = static_cast<uint32_t>(std::stoul(v));
        } else if (arg == "--seed") {
            std::string v;
            if (nextVal(v)) params.mcSeed = static_cast<uint32_t>(std::stoul(v));
        } else if (arg == "--progressive") {
            useProgressive = true;
        } else if (arg == "--test-progressive-parity") {
            testProgressiveParity = true;
        } else if (arg == "--test-lens-gates") {
            testLensGates = true;
        } else if (arg == "--test-v31-gates") {
            testV31Gates = true;
        } else if (arg == "--test-lab-chemistry") {
            testLabChemistry = true;
        } else if (arg == "--test-superia") {
            testSuperia = true;
        } else if (arg == "--test-date-stamp") {
            testDateStamp = true;
        } else if (arg == "--print-crystal-table") {
            printCrystalTable = true;
        } else if (arg == "--microscope") {
            std::string v;
            if (nextVal(v) && parseVec2(v, microscopeU, microscopeV)) {
                runMicroscope = true;
            }
        } else if (arg == "--bake-lut") {
            nextVal(bakeLutPath);
        }
    }

    // 0. Optional 16B-anchored dynamic crystal budget table across 10 MP / 12 MP / 12.5 MP
    if (printCrystalTable) {
        struct SensorRes { const char* label; uint32_t w; uint32_t h; };
        const SensorRes sensors[3] = {
            {"12.5 MP (4080x3060)", 4080u, 3060u},
            {"12.0 MP (4000x3000)", 4000u, 3000u},
            {"10.0 MP (3648x2736)", 3648u, 2736u},
        };
        std::cout << "[Strata 16B Crystal Anchor Table]\n"
                  << "Stock           | Anchor   | 4080x3060 (12.5MP)   | 4000x3000 (12.0MP)   | 3648x2736 (10.0MP)\n"
                  << "----------------+----------+----------------------+----------------------+---------------------\n";
        for (uint32_t s = 0; s < static_cast<uint32_t>(agx::StockId::COUNT); ++s) {
            const auto sid = static_cast<agx::StockId>(s);
            const auto& info = agx::getFilmStockInfo(sid);
            const uint64_t layers = info.isMonochrome ? 1ULL : 3ULL;
            std::cout << std::left << std::setw(15) << info.displayName << " | "
                      << std::right << std::fixed << std::setprecision(2)
                      << std::setw(6) << (static_cast<double>(info.targetFullFrameCrystals) / 1e9) << "B ";
            for (const auto& sr : sensors) {
                const uint32_t cpl = agx::computeDynamicCrystalsPerLayer(sid, sr.w, sr.h);
                const uint64_t total = static_cast<uint64_t>(sr.w) * sr.h * cpl * layers;
                std::cout << "| " << std::setw(3) << cpl << "/L ("
                          << std::setw(5) << std::setprecision(2) << (static_cast<double>(total) / 1e9) << "B)      ";
            }
            std::cout << "\n";
        }
        if (inputPath.empty() && !useSynthetic && calibrateStockArg.empty() && bakeLutPath.empty()) {
            return 0;
        }
    }

    // 1. Calibration mode (16-stop exposure wedge MC -> Hybrid parity fitter)
    if (!calibrateStockArg.empty()) {
        if (calibrateStockArg == "all") {
            for (uint32_t s = 0; s < static_cast<uint32_t>(agx::StockId::COUNT); ++s) {
                auto rep = agx::cli::calibrateStockHybridToMc(static_cast<agx::StockId>(s));
                agx::cli::printCalibrationReport(rep);
            }
        } else {
            agx::StockId sid = agx::StockId::PORTRA_400;
            if (!agx::stockIdFromString(calibrateStockArg.c_str(), sid)) {
                std::cerr << "Unknown calibration stock: " << calibrateStockArg << "\n";
                return 1;
            }
            auto rep = agx::cli::calibrateStockHybridToMc(sid);
            agx::cli::printCalibrationReport(rep);
        }
        return 0;
    }

    // 2. Initialize Vulkan 1.3 Compute Pipeline
    agx::FilmPipeline pipeline;
    std::string err;
    if (!pipeline.initialize(&err)) {
        std::cerr << "[ERROR] FilmPipeline::initialize failed: " << err << "\n";
        return 1;
    }
    std::cout << "[AgX CLI] Vulkan Compute GPU: " << pipeline.deviceName() << "\n";

    // Optional 33x33x33 3D LUT bake
    if (!bakeLutPath.empty()) {
        agx::Lut3DData lut = pipeline.bakeViewfinderLut3D(params.stock, params.exposureEv);
        if (lut.rgba8.empty()) {
            std::cerr << "[ERROR] bakeViewfinderLut3D failed\n";
            return 1;
        }
        std::ofstream f(bakeLutPath, std::ios::binary);
        f.write(reinterpret_cast<const char*>(lut.rgba8.data()),
                static_cast<std::streamsize>(lut.rgba8.size()));
        std::cout << "[AgX CLI] Baked " << lut.size << "^3 LUT (" << lut.rgba8.size()
                  << " bytes) in " << std::fixed << std::setprecision(2)
                  << lut.gpuDurationMs << " ms -> " << bakeLutPath << "\n";
        if (inputPath.empty() && !useSynthetic) {
            return 0;
        }
    }

    // 2.5 Optional standalone Superia X-TRA 400 sensitometry verification gate
    if (testSuperia) {
        std::cout << "[Strata v0.1.2 Gate] Superia X-TRA 400 Quantitative Sensitometry Audit\n";
        bool allOk = true;

        const auto& supInfo = agx::getFilmStockInfo(agx::StockId::SUPERIA_400);
        const auto& porInfo = agx::getFilmStockInfo(agx::StockId::PORTRA_400);
        const bool halThreshOk = supInfo.ubo.halationParams[0] > 1.0f;
        const bool grainGrittierOk = supInfo.ubo.grainParams[1] > porInfo.ubo.grainParams[1] &&
                                     supInfo.targetFullFrameCrystals < porInfo.targetFullFrameCrystals;
        std::cout << "  idName=" << supInfo.idName << " displayName=\"" << supInfo.displayName << "\""
                  << " halationThreshold=" << supInfo.ubo.halationParams[0]
                  << (halThreshOk ? " [>1.0 PASS]" : " [FAIL]")
                  << " grainAmp=" << supInfo.ubo.grainParams[1] << " vs Portra " << porInfo.ubo.grainParams[1]
                  << (grainGrittierOk ? " [GRITTIER PASS]\n" : " [FAIL]\n");
        if (!halThreshOk || !grainGrittierOk) allOk = false;

        // Build exact LinearRaw flat-patch loader where pixel val v -> Linear ACEScg (v/65535)
        auto makeFlatAces = [](uint16_t rawVal, uint32_t w = 256u, uint32_t h = 256u) {
            agx::RawImage flat{};
            flat.meta.width = w;
            flat.meta.height = h;
            flat.meta.format = agx::RawPixelFormat::LINEAR_RAW_RGB16;
            flat.meta.bitsPerSample = 16u;
            flat.meta.whiteLevel = {65535.f, 65535.f, 65535.f, 65535.f};
            flat.meta.blackLevel = {0.f, 0.f, 0.f, 0.f};
            flat.meta.asShotNeutral = {1.f, 1.f, 1.f};
            // Identity ForwardMatrix to D50 XYZ scaled so camToAcescg is ~identity on neutral gray:
            // Actually use standard sRGB D65 ForwardMatrix -> D50 XYZ -> ACEScg AP1 (neutral (v,v,v) -> (v,v,v))
            flat.meta.hasColorMatrix1 = true;
            flat.meta.colorMatrix1 = {1.f, 0.f, 0.f, 0.f, 1.f, 0.f, 0.f, 0.f, 1.f};
            flat.meta.hasForwardMatrix1 = true;
            flat.meta.forwardMatrix1 = {0.4360747f, 0.3850649f, 0.1430804f,
                                        0.2225045f, 0.7168786f, 0.0606169f,
                                        0.0139322f, 0.0971045f, 0.7141733f};
            flat.pixels.assign(static_cast<size_t>(w) * h * 3u, rawVal);
            return flat;
        };

        auto measureMeanRgb = [](const agx::FrameOutput& f) -> std::array<double, 3> {
            double sr = 0, sg = 0, sb = 0;
            const size_t n = static_cast<size_t>(f.width) * f.height;
            const bool isRgb8 = (f.target == agx::OutputTarget::EXPORT_SRGB_RGB8);
            const uint8_t* ptr = isRgb8 ? f.rgb8.data() : f.rgba8.data();
            const size_t stride = isRgb8 ? 3u : 4u;
            for (size_t i = 0; i < n; ++i) {
                sr += ptr[i * stride + 0u];
                sg += ptr[i * stride + 1u];
                sb += ptr[i * stride + 2u];
            }
            return {sr / std::max<size_t>(n, 1u), sg / std::max<size_t>(n, 1u), sb / std::max<size_t>(n, 1u)};
        };

        // 1. E = 0 true black anchor check (zero lifted green floor!)
        {
            auto blackImg = makeFlatAces(0u, 128u, 128u);
            if (!pipeline.loadNegative(blackImg, &err)) { std::cerr << err << "\n"; return 1; }
            agx::DarkroomParams p{};
            p.stock = agx::StockId::SUPERIA_400;
            p.renderScale = agx::RenderScale::FULL_RES;
            p.outputTarget = agx::OutputTarget::EXPORT_SRGB_RGB8;
            p.grainStrength = 0.0f;
            auto rHyb = pipeline.render(p, agx::GpuPriority::FOREGROUND_DARKROOM);
            auto mHyb = measureMeanRgb(rHyb);
            p.emulsionMode = agx::EmulsionMode::MONTE_CARLO;
            p.grainStrength = 1.0f;
            auto rMc = pipeline.render(p, agx::GpuPriority::FOREGROUND_DARKROOM);
            auto mMc = measureMeanRgb(rMc);
            const bool blackOk = (mHyb[0] <= 0.5 && mHyb[1] <= 0.5 && mHyb[2] <= 0.5) &&
                                 (mMc[0] <= 2.5 && mMc[1] <= 2.5 && mMc[2] <= 2.5);
            std::cout << std::fixed << std::setprecision(2)
                      << "  [E=0 Black Floor] Hybrid sRGB=(" << mHyb[0] << "," << mHyb[1] << "," << mHyb[2]
                      << ") MC sRGB=(" << mMc[0] << "," << mMc[1] << "," << mMc[2] << ")"
                      << (blackOk ? " [PASS]\n" : " [FAIL]\n");
            if (!blackOk) allOk = false;
        }

        // 2. Exposure Wedge (-3 EV, -2 EV, -1 EV, 0 EV, +1 EV, +2 EV, +3 EV) on 0.18 base flat gray
        {
            const uint16_t raw018 = static_cast<uint16_t>(std::lround(0.18 * 65535.0));
            auto grayImg = makeFlatAces(raw018, 128u, 128u);
            if (!pipeline.loadNegative(grayImg, &err)) { std::cerr << err << "\n"; return 1; }

            std::cout << "  [Superia 400 vs Portra 400 sRGB Exposure Wedge (0.18 ACEScg @ 0 EV)]\n"
                      << "    EV   | Superia Hyb (R,G,B)      | Superia MC (R,G,B)       | Portra Hyb (R,G,B)\n";
            double supMidHybL = 0, supMidMcL = 0;
            double supShGminusR = 0, supShBminusR = 0;
            double supSlope = 0, porSlope = 0;
            double supM1 = 0, supP1 = 0, porM1 = 0, porP1 = 0;

            for (float ev : {-3.0f, -2.0f, -1.0f, 0.0f, 1.0f, 2.0f, 3.0f}) {
                agx::DarkroomParams p{};
                p.stock = agx::StockId::SUPERIA_400;
                p.renderScale = agx::RenderScale::FULL_RES;
                p.outputTarget = agx::OutputTarget::EXPORT_SRGB_RGB8;
                p.exposureEv = ev;
                p.grainStrength = 0.0f;
                auto sh = pipeline.render(p, agx::GpuPriority::FOREGROUND_DARKROOM);
                auto msh = measureMeanRgb(sh);

                p.emulsionMode = agx::EmulsionMode::MONTE_CARLO;
                p.grainStrength = 1.0f;
                auto sm = pipeline.render(p, agx::GpuPriority::FOREGROUND_DARKROOM);
                auto msm = measureMeanRgb(sm);

                p.stock = agx::StockId::PORTRA_400;
                p.emulsionMode = agx::EmulsionMode::HYBRID;
                p.grainStrength = 0.0f;
                auto ph = pipeline.render(p, agx::GpuPriority::FOREGROUND_DARKROOM);
                auto mph = measureMeanRgb(ph);

                std::cout << "   " << std::setw(4) << std::setprecision(1) << std::showpos << ev << std::noshowpos
                          << " | (" << std::setw(6) << msh[0] << "," << std::setw(6) << msh[1] << "," << std::setw(6) << msh[2] << ")"
                          << " | (" << std::setw(6) << msm[0] << "," << std::setw(6) << msm[1] << "," << std::setw(6) << msm[2] << ")"
                          << " | (" << std::setw(6) << mph[0] << "," << std::setw(6) << mph[1] << "," << std::setw(6) << mph[2] << ")\n";

                const double shL = 0.2126 * msh[0] + 0.7152 * msh[1] + 0.0722 * msh[2];
                const double smL = 0.2126 * msm[0] + 0.7152 * msm[1] + 0.0722 * msm[2];
                const double phL = 0.2126 * mph[0] + 0.7152 * mph[1] + 0.0722 * mph[2];
                if (std::abs(ev - 0.0f) < 0.01f) { supMidHybL = shL; supMidMcL = smL; }
                if (std::abs(ev + 2.0f) < 0.01f) { supShGminusR = msh[1] - msh[0]; supShBminusR = msh[2] - msh[0]; }
                if (std::abs(ev + 1.0f) < 0.01f) { supM1 = shL; porM1 = phL; }
                if (std::abs(ev - 1.0f) < 0.01f) { supP1 = shL; porP1 = phL; }
            }
            supSlope = supP1 - supM1;
            porSlope = porP1 - porM1;
            const bool midOk = std::abs(supMidHybL - 118.0) <= 5.0 && std::abs(supMidMcL - 118.0) <= 6.0;
            const bool shadowCastOk = (supShGminusR > 2.0) && (supShBminusR > 0.5);
            const bool punchierOk = (supSlope > porSlope);
            std::cout << std::setprecision(2)
                      << "  [0 EV Anchor] HybL=" << supMidHybL << " McL=" << supMidMcL << " (target ~118)"
                      << (midOk ? " [PASS]\n" : " [FAIL]\n")
                      << "  [-2 EV Fuji Shadow Cast] (G-R)=" << supShGminusR << " (B-R)=" << supShBminusR
                      << (shadowCastOk ? " [PASS]\n" : " [FAIL]\n")
                      << "  [Midtone Contrast (-1..+1 EV)] Superia=" << supSlope << " vs Portra=" << porSlope
                      << (punchierOk ? " [PUNCHIER PASS]\n" : " [FAIL]\n");
            if (!midOk || !shadowCastOk || !punchierOk) allOk = false;
        }

        // 3. Hybrid vs MC 16-stop calibration RMSE check
        auto cal = agx::cli::calibrateStockHybridToMc(agx::StockId::SUPERIA_400);
        const bool rmseOk = cal.rmseBefore <= 0.018f;
        std::cout << "  [16-Stop MC-vs-Hybrid Parity] current RMSE=" << std::setprecision(4) << cal.rmseBefore
                  << " (fitted=" << cal.rmseAfter << ")" << (rmseOk ? " [PASS]\n" : " [NEEDS CALIBRATION]\n");
        if (!rmseOk) allOk = false;

        std::cout << (allOk ? "[Superia X-TRA 400 Gate] ALL CHECKS PASSED!\n"
                            : "[Superia X-TRA 400 Gate] SOME CHECKS FAILED!\n");
        return allOk ? 0 : 2;
    }

    // 2.6 Optional standalone Quartz Date Stamp verification gate
    if (testDateStamp) {
        std::cout << "[Strata v0.1.2 Gate] Physical Quartz Date Stamp Verification\n";
        bool allOk = true;

        // Dark 4:3 LinearRaw test frame (1200x900) so LED stamp & halation glow stand out cleanly
        agx::RawImage dark{};
        dark.meta.width = 1200u;
        dark.meta.height = 900u;
        dark.meta.format = agx::RawPixelFormat::LINEAR_RAW_RGB16;
        dark.meta.bitsPerSample = 16u;
        dark.meta.whiteLevel = {65535.f, 65535.f, 65535.f, 65535.f};
        dark.meta.blackLevel = {0.f, 0.f, 0.f, 0.f};
        dark.meta.asShotNeutral = {1.f, 1.f, 1.f};
        dark.meta.hasColorMatrix1 = true;
        dark.meta.colorMatrix1 = {1.f, 0.f, 0.f, 0.f, 1.f, 0.f, 0.f, 0.f, 1.f};
        dark.meta.hasForwardMatrix1 = true;
        dark.meta.forwardMatrix1 = {0.4360747f, 0.3850649f, 0.1430804f,
                                    0.2225045f, 0.7168786f, 0.0606169f,
                                    0.0139322f, 0.0971045f, 0.7141733f};
        dark.pixels.assign(static_cast<size_t>(dark.meta.width) * dark.meta.height * 3u, 2200u); // dark ~-2.4 EV
        if (!pipeline.loadNegative(dark, &err)) { std::cerr << err << "\n"; return 1; }

        // Measure peak RGB and centroid of bright LED pixels in the output RGBA8 frame
        struct StampStats {
            uint32_t brightCount = 0;
            double avgX = 0.0, avgY = 0.0;
            uint32_t maxR = 0, maxG = 0, maxB = 0;
        };
        auto analyzeStamp = [](const agx::FrameOutput& f, uint32_t thresh = 90u) {
            StampStats s{};
            double sx = 0, sy = 0;
            for (uint32_t y = 0; y < f.height; ++y) {
                for (uint32_t x = 0; x < f.width; ++x) {
                    const size_t idx = (static_cast<size_t>(y) * f.width + x) * 4u;
                    const uint32_t r = f.rgba8[idx + 0u];
                    const uint32_t g = f.rgba8[idx + 1u];
                    const uint32_t b = f.rgba8[idx + 2u];
                    s.maxR = std::max(s.maxR, r);
                    s.maxG = std::max(s.maxG, g);
                    s.maxB = std::max(s.maxB, b);
                    if (std::max({r, g, b}) >= thresh) {
                        ++s.brightCount;
                        sx += static_cast<double>(x) / static_cast<double>(f.width);
                        sy += static_cast<double>(y) / static_cast<double>(f.height);
                    }
                }
            }
            if (s.brightCount > 0u) {
                s.avgX = sx / static_cast<double>(s.brightCount);
                s.avgY = sy / static_cast<double>(s.brightCount);
            }
            return s;
        };

        // 1. Baseline OFF render
        agx::DarkroomParams baseP{};
        baseP.stock = agx::StockId::SUPERIA_400;
        baseP.renderScale = agx::RenderScale::FULL_RES;
        baseP.dateStampMode = 0u;
        auto offBefore = pipeline.render(baseP, agx::GpuPriority::FOREGROUND_DARKROOM);

        // 2. Test all 4 rotations (0, 90, 180, 270 CW) and verify raw centroid lands in exact quadrant!
        //    Expected raw (u, v) for upright bottom-right (uUp ~ 0.85, vUp ~ 0.93):
        //      0 deg:   raw (u ~ 0.86, v ~ 0.93)  -> x > 0.70, y > 0.85
        //      90 deg:  raw (u ~ 0.93, v ~ 0.14)  -> x > 0.85, y < 0.30
        //      180 deg: raw (u ~ 0.14, v ~ 0.07)  -> x < 0.30, y < 0.15
        //      270 deg: raw (u ~ 0.07, v ~ 0.86)  -> x < 0.15, y > 0.70
        for (uint32_t rot : {0u, 90u, 180u, 270u}) {
            agx::DarkroomParams rp = baseP;
            rp.dateStampMode = 2u;
            rp.dateStampFormat = 0u;
            rp.dateStampYear = 1998u;
            rp.dateStampMonth = 12u;
            rp.dateStampDay = 25u;
            rp.dateStampRotationDeg = rot;
            auto res = pipeline.render(rp, agx::GpuPriority::FOREGROUND_DARKROOM);
            auto st = analyzeStamp(res);
            bool posOk = (st.brightCount > 500u) && (st.maxR > 180u) && (st.maxR > st.maxB + 60u);
            if (rot == 0u)   posOk = posOk && (st.avgX > 0.70 && st.avgY > 0.85);
            if (rot == 90u)  posOk = posOk && (st.avgX > 0.85 && st.avgY < 0.35);
            if (rot == 180u) posOk = posOk && (st.avgX < 0.30 && st.avgY < 0.15);
            if (rot == 270u) posOk = posOk && (st.avgX < 0.15 && st.avgY > 0.65);
            std::cout << std::fixed << std::setprecision(3)
                      << "  [Rot " << std::setw(3) << rot << " deg] brightPx=" << st.brightCount
                      << " rawCentroid=(" << st.avgX << "," << st.avgY << ")"
                      << " peakRGB=(" << st.maxR << "," << st.maxG << "," << st.maxB << ")"
                      << " cacheHit=" << res.telemetry.pass3CacheHit
                      << (posOk ? " [PASS]\n" : " [FAIL]\n");
            if (!posOk) allOk = false;
        }

        // 3. Verify Pass 1 VRAM immutability: turning Date Stamp OFF again gives 0 bit diffs vs offBefore!
        auto offAfter = pipeline.render(baseP, agx::GpuPriority::FOREGROUND_DARKROOM);
        size_t immutDiffs = 0;
        for (size_t i = 0; i < offBefore.rgba8.size() && i < offAfter.rgba8.size(); ++i) {
            if (offBefore.rgba8[i] != offAfter.rgba8[i]) ++immutDiffs;
        }
        const bool immutOk = (immutDiffs == 0u) && !offAfter.telemetry.pass3CacheHit;
        std::cout << "  [Pass1 VRAM Immutability + Cache Invalidation] bitDiffs=" << immutDiffs
                  << (immutOk ? " [PASS]\n" : " [FAIL]\n");
        if (!immutOk) allOk = false;

        // 4. Verify Halation Map (Pass 2 X-Ray) lights up around the date stamp (proves pre-Pass 2 injection!)
        {
            agx::DarkroomParams hp = baseP;
            hp.stock = agx::StockId::PORTRA_400;
            hp.dateStampMode = 1u;
            hp.dateStampYear = 2026u;
            hp.dateStampMonth = 12u;
            hp.dateStampDay = 25u;
            hp.dateStampRotationDeg = 0u;
            hp.xrayStage = agx::XRayStage::PASS2_HALATION_MAP;
            auto hRes = pipeline.render(hp, agx::GpuPriority::FOREGROUND_DARKROOM);
            auto hSt = analyzeStamp(hRes, 40u);
            const bool halOk = (hSt.brightCount > 400u) && (hSt.maxR > 80u) && (hSt.avgX > 0.70 && hSt.avgY > 0.85);
            std::cout << "  [Pre-Pass2 Halation Proof (Portra 400)] halationPx=" << hSt.brightCount
                      << " peakRGB=(" << hSt.maxR << "," << hSt.maxG << "," << hSt.maxB << ")"
                      << (halOk ? " [PASS]\n" : " [FAIL]\n");
            if (!halOk) allOk = false;
        }

        // 5. Verify Tri-X 400 renders bright glowing white/silver digits (neutral R~G~B!)
        {
            agx::DarkroomParams tp = baseP;
            tp.stock = agx::StockId::TRIX_400;
            tp.dateStampMode = 2u;
            tp.dateStampFormat = 1u;
            tp.dateStampYear = 1994u;
            tp.dateStampMonth = 7u;
            tp.dateStampDay = 4u;
            tp.dateStampRotationDeg = 0u;
            auto tRes = pipeline.render(tp, agx::GpuPriority::FOREGROUND_DARKROOM);
            auto tSt = analyzeStamp(tRes, 120u);
            const bool monoOk = (tSt.brightCount > 500u) && (tSt.maxG > 190u) &&
                                (std::abs(int(tSt.maxR) - int(tSt.maxB)) <= 15);
            std::cout << "  [Tri-X 400 White/Silver LED] brightPx=" << tSt.brightCount
                      << " peakRGB=(" << tSt.maxR << "," << tSt.maxG << "," << tSt.maxB << ")"
                      << (monoOk ? " [PASS]\n" : " [FAIL]\n");
            if (!monoOk) allOk = false;
        }

        // 6. Verify ROI_TILE_1TO1 in bottom-right corner renders date stamp accurately!
        {
            agx::DarkroomParams rp = baseP;
            rp.stock = agx::StockId::SUPERIA_400;
            rp.renderScale = agx::RenderScale::ROI_TILE_1TO1;
            rp.roi = {800u, 600u, 400u, 300u};
            rp.dateStampMode = 2u;
            rp.dateStampFormat = 2u;
            rp.dateStampYear = 2001u;
            rp.dateStampMonth = 8u;
            rp.dateStampDay = 15u;
            rp.dateStampRotationDeg = 0u;
            auto rRes = pipeline.render(rp, agx::GpuPriority::FOREGROUND_DARKROOM);
            auto rSt = analyzeStamp(rRes, 90u);
            const bool roiOk = (rSt.brightCount > 500u) && (rSt.maxR > 180u);
            std::cout << "  [ROI_TILE_1TO1 Bottom-Right] brightPx=" << rSt.brightCount
                      << " peakRGB=(" << rSt.maxR << "," << rSt.maxG << "," << rSt.maxB << ")"
                      << (roiOk ? " [PASS]\n" : " [FAIL]\n");
            if (!roiOk) allOk = false;
        }

        std::cout << (allOk ? "[Quartz Date Stamp Gate] ALL CHECKS PASSED!\n"
                            : "[Quartz Date Stamp Gate] SOME CHECKS FAILED!\n");
        return allOk ? 0 : 2;
    }

    // 3. Load DNG or Synthetic Bayer+GainMap Negative
    agx::RawImage raw;
    if (useSynthetic) {
        std::cout << "[AgX CLI] Generating synthetic Bayer CFA + GainMap test image ("
                  << synthW << "x" << synthH << ")...\n";
        raw = agx::makeSyntheticBayerTestImage(synthW, synthH);
    } else if (!inputPath.empty()) {
        std::cout << "[AgX CLI] Loading DNG: " << inputPath << "\n";
        agx::DngLoadResult dng = agx::loadDngFromFile(inputPath);
        if (!dng.ok) {
            std::cerr << "[ERROR] loadDngFromFile failed: " << dng.error << "\n";
            return 1;
        }
        raw = std::move(dng.image);
        std::cout << "[AgX CLI] Loaded " << raw.meta.width << "x" << raw.meta.height
                  << " format=" << (raw.meta.format == agx::RawPixelFormat::LINEAR_RAW_RGB16 ? "LinearRaw-RGB16" : "Bayer-CFA-U16")
                  << " compression=" << raw.meta.compression
                  << " gainMaps=" << raw.meta.opcodeList2GainMaps.size()
                  << " orient=" << raw.meta.orientation << "\n";
    } else {
        std::cerr << "[ERROR] Specify --input <file.dng>, --synthetic, --bake-lut, or --calibrate-stock\n";
        return 1;
    }

    if (!pipeline.loadNegative(raw, &err)) {
        std::cerr << "[ERROR] loadNegative failed: " << err << "\n";
        return 1;
    }

    // 3.5 Optional 3D Grain Microscope Slab Sampler Verification
    if (runMicroscope) {
        agx::MicroscopeSlabResult slab = pipeline.sampleMicroscopeSlab(
            params, microscopeU, microscopeV, 60.0f, 60.0f);
        if (!slab.ok) {
            std::cerr << "[ERROR] sampleMicroscopeSlab failed: " << slab.error << "\n";
            return 1;
        }
        uint32_t layerCounts[3] = {0, 0, 0};
        uint32_t strataCounts[3] = {0, 0, 0};
        uint32_t flagCounts[3] = {0, 0, 0};
        float zMin[3] = {99.f, 99.f, 99.f};
        float zMax[3] = {-1.f, -1.f, -1.f};
        for (const auto& c : slab.crystals) {
            if (c.layerIndex < 3u) {
                ++layerCounts[c.layerIndex];
                zMin[c.layerIndex] = std::min(zMin[c.layerIndex], c.zUm);
                zMax[c.layerIndex] = std::max(zMax[c.layerIndex], c.zUm);
            }
            if (c.stratumIndex < 3u) {
                ++strataCounts[c.stratumIndex];
            }
            if (c.exposedFlag < 3u) {
                ++flagCounts[c.exposedFlag];
            }
        }
        const float exposedRatio = slab.totalCrystals > 0u
            ? (100.0f * static_cast<float>(slab.exposedCount) / static_cast<float>(slab.totalCrystals))
            : 0.0f;
        std::cout << std::fixed << std::setprecision(3)
                  << "[AgX Microscope] Patch (" << slab.centerU << ", " << slab.centerV
                  << ") " << slab.patchWidthUm << "x" << slab.patchHeightUm << " um\n"
                  << "  Emitted crystals:   " << slab.totalCrystals
                  << " (physical in patch: " << slab.physicalTotalCrystals << ")\n"
                  << "  Exposed / Dye:      " << slab.exposedCount
                  << " (" << std::setprecision(1) << exposedRatio << "%)"
                  << " | flags(unexp/dev/fog)=" << flagCounts[0] << "/" << flagCounts[1] << "/" << flagCounts[2] << "\n"
                  << "  Mean Density (CMY): (" << std::setprecision(4)
                  << slab.meanDensityC << ", " << slab.meanDensityM << ", " << slab.meanDensityY << ")\n"
                  << "  Layer Z-bands (um): R=" << layerCounts[0] << " [" << std::setprecision(2) << zMin[0] << ".." << zMax[0]
                  << "] G=" << layerCounts[1] << " [" << zMin[1] << ".." << zMax[1]
                  << "] B=" << layerCounts[2] << " [" << zMin[2] << ".." << zMax[2] << "]\n"
                  << "  Strata (F/M/S):     " << strataCounts[0] << " / " << strataCounts[1] << " / " << strataCounts[2] << "\n"
                  << "  GPU duration:       " << slab.gpuDurationMs << " ms\n";

        // Second warm drag sample at (u+0.02, v+0.02) to measure interactive crosshair drag latency
        agx::MicroscopeSlabResult warmSlab = pipeline.sampleMicroscopeSlab(
            params, std::min(microscopeU + 0.02f, 0.98f), std::min(microscopeV + 0.02f, 0.98f), 60.0f, 60.0f);
        if (warmSlab.ok) {
            std::cout << "  Warm crosshair drag GPU duration: " << std::setprecision(2)
                      << warmSlab.gpuDurationMs << " ms (" << warmSlab.totalCrystals << " crystals)\n";
        }
        return 0;
    }

    // 3.6 Optional Progressive Bath vs Single-Shot Adaptive MC Parity Gate (RMSE < 0.002)
    if (testProgressiveParity) {
        agx::DarkroomParams p = params;
        p.emulsionMode = agx::EmulsionMode::MONTE_CARLO;
        p.outputTarget = agx::OutputTarget::DISPLAY_RGBA8;
        uint32_t passCallbacks = 0;
        agx::FrameOutput prog = pipeline.renderProgressive(
            p, agx::GpuPriority::FOREGROUND_DARKROOM,
            [&](const agx::DevelopmentPassEvent& ev, const uint8_t*) {
                ++passCallbacks;
                std::cout << "  [Bath " << ev.passIndex << "/" << ev.totalPasses << "] "
                          << std::fixed << std::setprecision(1) << (ev.progress01 * 100.0f) << "% "
                          << ev.stageLabel << " | gpu=" << std::setprecision(2) << ev.gpuMs
                          << " ms | crystals=" << ev.cumulativeCrystals << "\n";
            });
        if (!prog.ok) {
            std::cerr << "[ERROR] Progressive render failed: " << prog.error << "\n";
            return 1;
        }
        // Reload negative so Pass3CacheKey does NOT short-circuit the single-shot MC parity reference!
        if (!pipeline.loadNegative(raw, &err)) {
            std::cerr << "[ERROR] reloadNegative failed: " << err << "\n";
            return 1;
        }
        agx::FrameOutput single = pipeline.render(p, agx::GpuPriority::FOREGROUND_DARKROOM);
        if (!single.ok || single.telemetry.pass3CacheHit) {
            std::cerr << "[ERROR] Single-shot MC render failed or unexpectedly hit cache: " << single.error << "\n";
            return 1;
        }
        if (prog.rgba8.size() != single.rgba8.size() || prog.rgba8.empty()) {
            std::cerr << "[ERROR] Dimension mismatch in parity check\n";
            return 1;
        }
        double sumSq = 0.0;
        double maxDiff = 0.0;
        const size_t nPix = static_cast<size_t>(prog.width) * prog.height;
        for (size_t i = 0; i < nPix; ++i) {
            for (int ch = 0; ch < 3; ++ch) {
                const double a = static_cast<double>(prog.rgba8[i * 4u + ch]) / 255.0;
                const double b = static_cast<double>(single.rgba8[i * 4u + ch]) / 255.0;
                const double d = std::abs(a - b);
                sumSq += d * d;
                if (d > maxDiff) maxDiff = d;
            }
        }
        const double rmse = std::sqrt(sumSq / static_cast<double>(nPix * 3u));
        std::cout << std::fixed << std::setprecision(6)
                  << "[AgX Parity] Progressive vs Single-Shot MC (" << prog.width << "x" << prog.height << ")\n"
                  << "  Callbacks: " << passCallbacks
                  << " | Unique crystals: " << prog.telemetry.totalUniqueCrystals << "\n"
                  << "  Progressive Pass 3 GPU: " << std::setprecision(2) << prog.telemetry.pass3Ms << " ms\n"
                  << "  Single-Shot Pass 3 GPU: " << single.telemetry.pass3Ms << " ms\n"
                  << "  Pixel RMSE: " << std::setprecision(6) << rmse
                  << " | Max channel diff: " << maxDiff
                  << (rmse < 0.002 ? "  [PASS < 0.002]\n" : "  [FAIL >= 0.002]\n");
        if (!outPath.empty() && outPath != "output.png") {
            saveFrameOutput(outPath, prog);
        }
        return (rmse < 0.002) ? 0 : 2;
    }

    // 3.7 Optional Pass 1.5 Patent Lens Optics Gates (flat-gray zero DC shift + all 4 lenses GPU ms)
    if (testLensGates) {
        // Gate A: Flat mid-gray 18% LinearRaw test (zero center DC shift & zero neutral cast)
        {
            agx::RawImage flat{};
            flat.meta.width = 1280u;
            flat.meta.height = 960u;
            flat.meta.format = agx::RawPixelFormat::LINEAR_RAW_RGB16;
            flat.meta.bitsPerSample = 16u;
            flat.meta.whiteLevel = {65535.f, 65535.f, 65535.f, 65535.f};
            flat.meta.blackLevel = {0.f, 0.f, 0.f, 0.f};
            flat.meta.asShotNeutral = {1.f, 1.f, 1.f};
            flat.meta.hasColorMatrix1 = true;
            flat.meta.colorMatrix1 = {1.f, 0.f, 0.f, 0.f, 1.f, 0.f, 0.f, 0.f, 1.f};
            flat.meta.hasForwardMatrix1 = true;
            flat.meta.forwardMatrix1 = {0.4360747f, 0.3850649f, 0.1430804f,
                                        0.2225045f, 0.7168786f, 0.0606169f,
                                        0.0139322f, 0.0971045f, 0.7141733f};
            flat.pixels.assign(static_cast<size_t>(flat.meta.width) * flat.meta.height * 3u, 11796u); // ~0.18
            agx::FilmPipeline flatPipe;
            std::string ferr;
            if (!flatPipe.initialize(&ferr) || !flatPipe.loadNegative(flat, &ferr)) {
                std::cerr << "[ERROR] flatPipe init failed: " << ferr << "\n";
                return 1;
            }
            agx::DarkroomParams fp{};
            fp.renderScale = agx::RenderScale::FULL_RES;
            fp.xrayStage = agx::XRayStage::PASS1_5_LENS_OPTICS;
            fp.cropFactor = 1.52f;
            fp.lensProfileId = 0u;
            auto refOut = flatPipe.render(fp, agx::GpuPriority::FOREGROUND_DARKROOM);
            const size_t cIdx = (static_cast<size_t>(refOut.height / 2u) * refOut.width + (refOut.width / 2u)) * 4u;
            const int refR = refOut.rgba8[cIdx + 0], refG = refOut.rgba8[cIdx + 1], refB = refOut.rgba8[cIdx + 2];
            std::cout << "[AgX Lens Gate] Flat-Gray Center Ref (Lens Off): RGB=("
                      << refR << "," << refG << "," << refB << ") pass1_5Ms=" << refOut.telemetry.pass1_5Ms << "\n";

            bool allFlatOk = (refOut.telemetry.pass1_5Ms == 0.0f);
            for (uint32_t lid = 1u; lid <= 4u; ++lid) {
                fp.lensProfileId = lid;
                fp.opticalStopF = 1.4f;
                auto lo = flatPipe.render(fp, agx::GpuPriority::FOREGROUND_DARKROOM);
                const int r = lo.rgba8[cIdx + 0], g = lo.rgba8[cIdx + 1], b = lo.rgba8[cIdx + 2];
                const int maxShift = std::max({std::abs(r - refR), std::abs(g - refG), std::abs(b - refB)});
                // Verify corner vignetting stays physically darker than center (vignetted SA glow)
                const size_t cornerIdx = (static_cast<size_t>(4) * lo.width + 4u) * 4u;
                const int cornerG = lo.rgba8[cornerIdx + 1];
                std::cout << "  Lens " << lid << " (f/1.4): center RGB=(" << r << "," << g << "," << b
                          << ") cornerG=" << cornerG << " maxShift=" << maxShift << "/255 | pass1_5Ms="
                          << std::fixed << std::setprecision(2) << lo.telemetry.pass1_5Ms << " ms "
                          << ((maxShift <= 1 && cornerG <= g) ? "[PASS]\n" : "[FAIL]\n");
                if (maxShift > 1 || cornerG > g) allFlatOk = false;
            }
            // Verify cropFactor = 1.0 barrel auto-fit (Super Speed lens 2) renders cleanly without edge fail
            fp.cropFactor = 1.0f;
            fp.lensProfileId = 2u;
            fp.opticalStopF = 1.4f;
            auto fitOut = flatPipe.render(fp, agx::GpuPriority::FOREGROUND_DARKROOM);
            const size_t fitC = (static_cast<size_t>(fitOut.height / 2u) * fitOut.width + (fitOut.width / 2u)) * 4u;
            const int fitShift = std::max({
                std::abs(int(fitOut.rgba8[fitC + 0]) - refR),
                std::abs(int(fitOut.rgba8[fitC + 1]) - refG),
                std::abs(int(fitOut.rgba8[fitC + 2]) - refB)
            });
            std::cout << "  Lens 2 crop=1.0 auto-fit (" << fitOut.width << "x" << fitOut.height
                      << "): center maxShift=" << fitShift << "/255 " << (fitShift <= 1 ? "[PASS]\n" : "[FAIL]\n");
            if (fitShift > 1) allFlatOk = false;
            if (!allFlatOk) return 2;
        }

        // Gate B: Real DNG proxy timings across Lens:Off + all 4 lenses at cropFactor=1.52
        agx::DarkroomParams lp = params;
        lp.renderScale = agx::RenderScale::PROXY_2MP;
        lp.emulsionMode = agx::EmulsionMode::HYBRID;
        if (lp.cropFactor < 1.01f) lp.cropFactor = 1.52f;

        lp.lensProfileId = 0u;
        lp.mcSeed = 100u;
        auto off1 = pipeline.render(lp, agx::GpuPriority::FOREGROUND_DARKROOM);
        lp.mcSeed = 100u;
        // Reload or verify Pass3CacheKey bit-identity
        auto off2 = pipeline.render(lp, agx::GpuPriority::FOREGROUND_DARKROOM);
        size_t offDiffs = 0;
        for (size_t i = 0; i < off1.rgba8.size(); ++i) {
            if (off1.rgba8[i] != off2.rgba8[i]) ++offDiffs;
        }
        std::cout << "[AgX Lens Gate] Real Frame (" << off1.width << "x" << off1.height
                  << ", crop=" << lp.cropFactor << ") Lens Off bypass: pass1_5Ms="
                  << off1.telemetry.pass1_5Ms << " ms, bitDiffs=" << offDiffs
                  << ", cacheHit2=" << (off2.telemetry.pass3CacheHit ? "true" : "false") << "\n";

        const char* names[5] = {"Off", "Summilux35", "SuperSpeed35", "NikkorO35", "Biogon35"};
        for (uint32_t lid = 1u; lid <= 4u; ++lid) {
            lp.lensProfileId = lid;
            lp.opticalStopF = 1.4f;
            // Warmup + measured run (distinct mcSeed so Pass3CacheKey misses and Pass 1.5 executes!)
            lp.mcSeed = 100u + lid;
            (void)pipeline.render(lp, agx::GpuPriority::FOREGROUND_DARKROOM);
            lp.mcSeed = 200u + lid;
            auto res = pipeline.render(lp, agx::GpuPriority::FOREGROUND_DARKROOM);
            std::cout << "  Lens " << lid << " (" << names[lid] << " f/1.4): Pass1.5="
                      << std::fixed << std::setprecision(2) << res.telemetry.pass1_5Ms
                      << " ms | Pass2=" << res.telemetry.pass2Ms
                      << " ms | Pass3A=" << res.telemetry.pass3Ms
                      << " ms | Pass4=" << res.telemetry.pass4Ms
                      << " ms | Total=" << res.telemetry.totalMs << " ms\n";
        }
        return 0;
    }

    // 3.8 v3.1 Reliability + Full-Res Progressive MC + Pass3CacheKey + Aspect Ratios + Idle VRAM Release
    if (testV31Gates) {
        bool allOk = true;
        std::cout << "[AgX v3.1 Gates] Running 4-part engine reliability suite...\n";

        // Gate 1: All 4 aspect ratios (4:3, 3:2, 16:9, 1:1) with even P010 dimensions at crop=1.0 & 1.52
        const char* aspectNames[4] = {"4:3", "3:2", "16:9", "1:1"};
        for (float cf : {1.0f, 1.52f}) {
            for (uint32_t am = 0u; am < 4u; ++am) {
                agx::DarkroomParams ap = params;
                ap.renderScale = agx::RenderScale::FULL_RES;
                ap.emulsionMode = agx::EmulsionMode::HYBRID;
                ap.outputTarget = agx::OutputTarget::EXPORT_P010_P3;
                ap.cropFactor = cf;
                ap.aspectRatioMode = am;
                auto r = pipeline.render(ap, agx::GpuPriority::FOREGROUND_DARKROOM);
                const bool evenOk = r.ok && ((r.width & 1u) == 0u) && ((r.height & 1u) == 0u) &&
                                    !r.p010Y.empty() && !r.p010UV.empty();
                std::cout << "  [Aspect " << aspectNames[am] << " crop=" << std::fixed << std::setprecision(2)
                          << cf << "] " << r.width << "x" << r.height
                          << " P010=(" << r.p010Y.size() << "/" << r.p010UV.size() << ")"
                          << (evenOk ? " [PASS]\n" : " [FAIL]\n");
                if (!evenOk) allOk = false;
            }
        }

        // Gate 2: FULL_RES Progressive Bath MC with lightweight previewMaxLongEdge=1600
        agx::DarkroomParams fp = params;
        fp.renderScale = agx::RenderScale::FULL_RES;
        fp.emulsionMode = agx::EmulsionMode::MONTE_CARLO;
        fp.outputTarget = agx::OutputTarget::DISPLAY_RGBA8;
        fp.cropFactor = (params.cropFactor > 1.01f) ? params.cropFactor : 1.52f;
        fp.aspectRatioMode = 1u; // 3:2
        fp.grainStrength = 2.0f; // Fast full-res bath verification (~5 s on Adreno 740, full 21 stages!)
        fp.previewMaxLongEdge = 1600u;

        uint32_t bathCallbacks = 0u;
        uint32_t cbW = 0u, cbH = 0u;
        auto fullProg = pipeline.renderProgressive(
            fp, agx::GpuPriority::FOREGROUND_DARKROOM,
            [&](const agx::DevelopmentPassEvent& ev, const uint8_t* px) {
                ++bathCallbacks;
                if (px) { cbW = ev.width; cbH = ev.height; }
            });
        const bool progOk = fullProg.ok && bathCallbacks >= 18u &&
                            fullProg.width <= 1600u && fullProg.height <= 1600u &&
                            cbW == fullProg.width && cbH == fullProg.height &&
                            fullProg.telemetry.evaluatedCrystals > 0u &&
                            !fullProg.telemetry.pass3CacheHit;
        std::cout << "  [FULL_RES Progressive Bath] preview=" << fullProg.width << "x" << fullProg.height
                  << " callbacks=" << bathCallbacks
                  << " submits=" << fullProg.telemetry.gpuSubmitCount
                  << " avgSub=" << std::fixed << std::setprecision(1) << fullProg.telemetry.avgSubmitMs << "ms"
                  << " cpl=" << fullProg.telemetry.crystalsPerLayer
                  << " pass3Ms=" << fullProg.telemetry.pass3Ms
                  << " evalCrystals=" << fullProg.telemetry.evaluatedCrystals
                  << " totalCrystals=" << fullProg.telemetry.totalUniqueCrystals
                  << (progOk ? " [PASS]\n" : " [FAIL]\n");
        if (!progOk) allOk = false;

        // Gate 3: Instant Pass3CacheKey hits for NEG toggle, POS toggle, full-res P010 Save, and sRGB Save!
        auto checkCacheHit = [&](const char* label, agx::XRayStage xray, agx::OutputTarget target,
                                 uint32_t previewMax, bool expectFullRes) {
            agx::DarkroomParams cp = fp;
            cp.xrayStage = xray;
            cp.outputTarget = target;
            cp.previewMaxLongEdge = previewMax;
            auto cr = pipeline.render(cp, agx::GpuPriority::FOREGROUND_DARKROOM);
            const bool sizeOk = expectFullRes
                ? (std::max(cr.width, cr.height) > 1600u)
                : (std::max(cr.width, cr.height) <= 1600u);
            const bool hitOk = cr.ok && cr.telemetry.pass3CacheHit &&
                               cr.telemetry.pass3Ms == 0.0f &&
                               cr.telemetry.pass4Ms < 35.0f && sizeOk;
            std::cout << "  [Cache " << label << "] " << cr.width << "x" << cr.height
                      << " hit=" << (cr.telemetry.pass3CacheHit ? "true" : "false")
                      << " pass3=" << std::fixed << std::setprecision(2) << cr.telemetry.pass3Ms
                      << " ms pass4=" << cr.telemetry.pass4Ms
                      << " ms total=" << cr.telemetry.totalMs << " ms"
                      << (hitOk ? " [PASS]\n" : " [FAIL]\n");
            if (!hitOk) allOk = false;
        };
        checkCacheHit("NEG toggle", agx::XRayStage::PASS3_EMULSION_DENSITY, agx::OutputTarget::DISPLAY_RGBA8, 1600u, false);
        checkCacheHit("POS toggle", agx::XRayStage::FINAL, agx::OutputTarget::DISPLAY_RGBA8, 1600u, false);
        checkCacheHit("Full-Res P010 Save", agx::XRayStage::FINAL, agx::OutputTarget::EXPORT_P010_P3, 0u, true);
        checkCacheHit("Full-Res sRGB Save", agx::XRayStage::FINAL, agx::OutputTarget::EXPORT_SRGB_RGB8, 0u, true);

        // Gate 4: releaseIdleWorkingMemory() + reload safety
        pipeline.releaseIdleWorkingMemory();
        const bool releasedOk = !pipeline.hasActiveNegative();
        const bool reloadedOk = pipeline.loadNegative(raw, &err);
        agx::DarkroomParams postP = params;
        postP.renderScale = agx::RenderScale::PROXY_2MP;
        postP.emulsionMode = agx::EmulsionMode::HYBRID;
        auto postR = pipeline.render(postP, agx::GpuPriority::FOREGROUND_DARKROOM);
        const bool idleGateOk = releasedOk && reloadedOk && postR.ok && !postR.telemetry.pass3CacheHit;
        std::cout << "  [Idle VRAM Release + Reload] released=" << (releasedOk ? "true" : "false")
                  << " reloaded=" << (reloadedOk ? "true" : "false")
                  << " postRender=" << postR.width << "x" << postR.height
                  << " (" << std::fixed << std::setprecision(1) << postR.telemetry.totalMs << " ms)"
                  << (idleGateOk ? " [PASS]\n" : " [FAIL]\n");
        if (!idleGateOk) allOk = false;

        std::cout << (allOk ? "[AgX v3.1 Gates] ALL GATES PASSED!\n" : "[AgX v3.1 Gates] SOME GATES FAILED!\n");
        return allOk ? 0 : 2;
    }

    // 3.9 Lab Photochemistry Verification Gates (Push/Pull + Bleach Bypass + Pass3CacheKey + Tri-X no-op)
    if (testLabChemistry) {
        auto computeImageMetrics = [](const agx::FrameOutput& f) {
            struct Metrics { double meanL = 0, stdL = 0, meanChroma = 0, shadowMean = 0, localGrainRms = 0; };
            Metrics m{};
            const size_t n = static_cast<size_t>(f.width) * f.height;
            if (n == 0 || f.rgba8.size() < n * 4u) return m;
            std::vector<double> luma(n);
            double sumL = 0.0, sumC = 0.0;
            std::vector<double> sortedL;
            sortedL.reserve(n / 16u + 1u);
            for (size_t i = 0; i < n; ++i) {
                const double r = f.rgba8[i * 4u + 0u] / 255.0;
                const double g = f.rgba8[i * 4u + 1u] / 255.0;
                const double b = f.rgba8[i * 4u + 2u] / 255.0;
                const double l = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                luma[i] = l;
                sumL += l;
                const double maxC = std::max({r, g, b});
                const double minC = std::min({r, g, b});
                sumC += (maxC - minC);
                if ((i & 15u) == 0u) sortedL.push_back(l);
            }
            m.meanL = sumL / static_cast<double>(n);
            m.meanChroma = sumC / static_cast<double>(n);
            double varSum = 0.0;
            for (double l : luma) { const double d = l - m.meanL; varSum += d * d; }
            m.stdL = std::sqrt(varSum / static_cast<double>(n));
            std::sort(sortedL.begin(), sortedL.end());
            const size_t p10 = std::max<size_t>(1u, sortedL.size() / 10u);
            double shSum = 0.0;
            for (size_t i = 0; i < p10; ++i) shSum += sortedL[i];
            m.shadowMean = shSum / static_cast<double>(p10);
            // High-frequency horizontal gradient RMS (measures physical grain texture)
            double hfSq = 0.0;
            size_t hfN = 0;
            for (uint32_t y = 1; y + 1 < f.height; y += 2) {
                for (uint32_t x = 1; x + 1 < f.width; x += 2) {
                    const size_t idx = static_cast<size_t>(y) * f.width + x;
                    const double lap = luma[idx] - 0.5 * (luma[idx - 1] + luma[idx + 1]);
                    hfSq += lap * lap;
                    ++hfN;
                }
            }
            m.localGrainRms = std::sqrt(hfSq / std::max<size_t>(hfN, 1u));
            return m;
        };

        bool allOk = true;
        std::cout << "[Strata Lab Photochemistry Gates] Running Bleach Bypass + Push/Pull verification...\n";

        // Gate B: Bleach Bypass (0.0 -> 0.5 -> 1.0) on cached FULL_RES MC Portra 400
        agx::DarkroomParams bp = params;
        bp.stock = agx::StockId::PORTRA_400;
        bp.renderScale = agx::RenderScale::FULL_RES;
        bp.emulsionMode = agx::EmulsionMode::MONTE_CARLO;
        bp.outputTarget = agx::OutputTarget::DISPLAY_RGBA8;
        bp.cropFactor = 1.52f;
        bp.grainStrength = 2.0f;
        bp.previewMaxLongEdge = 1600u;
        bp.pushPullStops = 0.0f;
        bp.bleachBypass = 0.0f;
        auto b0 = pipeline.renderProgressive(bp, agx::GpuPriority::FOREGROUND_DARKROOM);
        bp.bleachBypass = 0.5f;
        auto b5 = pipeline.render(bp, agx::GpuPriority::FOREGROUND_DARKROOM);
        bp.bleachBypass = 1.0f;
        auto b10 = pipeline.render(bp, agx::GpuPriority::FOREGROUND_DARKROOM);
        auto m0 = computeImageMetrics(b0);
        auto m5 = computeImageMetrics(b5);
        auto m10 = computeImageMetrics(b10);
        const bool bleachCacheOk =
            b0.ok && b5.ok && b10.ok &&
            b5.telemetry.pass3CacheHit && b5.telemetry.pass3Ms == 0.0f &&
            b10.telemetry.pass3CacheHit && b10.telemetry.pass3Ms == 0.0f &&
            (m10.meanChroma < m5.meanChroma) && (m5.meanChroma < m0.meanChroma) &&
            (m10.stdL > m0.stdL);
        std::cout << std::fixed << std::setprecision(4)
                  << "  [Bleach Bypass Portra400 Full-Res MC Cache]\n"
                  << "    beta=0.0: chroma=" << m0.meanChroma << " stdL=" << m0.stdL << " meanL=" << m0.meanL << "\n"
                  << "    beta=0.5: chroma=" << m5.meanChroma << " stdL=" << m5.stdL << " meanL=" << m5.meanL
                  << " | hit=" << b5.telemetry.pass3CacheHit << " pass3=" << std::setprecision(2) << b5.telemetry.pass3Ms
                  << "ms pass4=" << b5.telemetry.pass4Ms << "ms total=" << b5.telemetry.totalMs << "ms\n"
                  << std::setprecision(4)
                  << "    beta=1.0: chroma=" << m10.meanChroma << " stdL=" << m10.stdL << " meanL=" << m10.meanL
                  << " | hit=" << b10.telemetry.pass3CacheHit << " pass3=" << std::setprecision(2) << b10.telemetry.pass3Ms
                  << "ms pass4=" << b10.telemetry.pass4Ms << "ms total=" << b10.telemetry.totalMs << "ms"
                  << (bleachCacheOk ? " [PASS]\n" : " [FAIL]\n");
        if (!bleachCacheOk) allOk = false;

        // Tri-X 400 Bleach Bypass exact no-op (0 bit diffs!)
        agx::DarkroomParams tp = params;
        tp.stock = agx::StockId::TRIX_400;
        tp.renderScale = agx::RenderScale::PROXY_2MP;
        tp.emulsionMode = agx::EmulsionMode::HYBRID;
        tp.cropFactor = 1.52f;
        tp.bleachBypass = 0.0f;
        auto t0 = pipeline.render(tp, agx::GpuPriority::FOREGROUND_DARKROOM);
        tp.bleachBypass = 1.0f;
        auto t1 = pipeline.render(tp, agx::GpuPriority::FOREGROUND_DARKROOM);
        size_t trixDiffs = 0;
        for (size_t i = 0; i < t0.rgba8.size() && i < t1.rgba8.size(); ++i) {
            if (t0.rgba8[i] != t1.rgba8[i]) ++trixDiffs;
        }
        const bool trixOk = t0.ok && t1.ok && t1.telemetry.pass3CacheHit && trixDiffs == 0u;
        std::cout << "  [Bleach Bypass Tri-X 400 No-Op] cacheHit=" << t1.telemetry.pass3CacheHit
                  << " bitDiffs=" << trixDiffs << (trixOk ? " [PASS]\n" : " [FAIL]\n");
        if (!trixOk) allOk = false;

        // Gate C: Push/Pull (-1.0, 0.0, +2.0) on Portra 400 (Hybrid AND MC parity + fog + grain + contrast)
        std::cout << "  [Push/Pull Portra400 Proxy Hybrid vs MC (-1.0 / 0.0 / +2.0 stops)]\n";
        double stdPull = 0, stdZero = 0, stdPush = 0;
        double grainZero = 0, grainPush = 0;
        bool pushCacheInvalidated = false;
        for (float pStop : {-1.0f, 0.0f, 2.0f}) {
            agx::DarkroomParams pp = params;
            pp.stock = agx::StockId::PORTRA_400;
            pp.renderScale = agx::RenderScale::PROXY_2MP;
            pp.cropFactor = 1.52f;
            pp.grainStrength = 1.6f;
            pp.pushPullStops = pStop;
            pp.bleachBypass = 0.0f;

            pp.emulsionMode = agx::EmulsionMode::HYBRID;
            auto hyb = pipeline.render(pp, agx::GpuPriority::FOREGROUND_DARKROOM);
            if (pStop == 2.0f) pushCacheInvalidated = !hyb.telemetry.pass3CacheHit;

            pp.emulsionMode = agx::EmulsionMode::MONTE_CARLO;
            auto mc = pipeline.renderProgressive(pp, agx::GpuPriority::FOREGROUND_DARKROOM);
            auto mh = computeImageMetrics(hyb);
            auto mm = computeImageMetrics(mc);
            const double meanDiff = std::abs(mh.meanL - mm.meanL);
            if (pStop < -0.5f) stdPull = mm.stdL;
            else if (std::abs(pStop) < 0.1f) { stdZero = mm.stdL; grainZero = mm.localGrainRms; }
            else { stdPush = mm.stdL; grainPush = mm.localGrainRms; }
            std::cout << std::fixed << std::setprecision(4)
                      << "    push=" << std::setprecision(1) << std::showpos << pStop << std::noshowpos
                      << " | MC(meanL=" << std::setprecision(4) << mm.meanL
                      << " stdL=" << mm.stdL << " sh10=" << mm.shadowMean << " grainRMS=" << mm.localGrainRms << ")"
                      << " | Hyb(meanL=" << mh.meanL << " stdL=" << mh.stdL << ") | |dMeanL|=" << meanDiff << "\n";
            if (!hyb.ok || !mc.ok || meanDiff > 0.045) allOk = false;
        }
        // Check Microscope fog & crystal activation increase on push=+2.0 vs 0.0
        agx::DarkroomParams mp = params;
        mp.stock = agx::StockId::PORTRA_400;
        mp.cropFactor = 1.52f;
        mp.pushPullStops = 0.0f;
        auto ms0 = pipeline.sampleMicroscopeSlab(mp, 0.5f, 0.5f, 60.0f, 60.0f);
        mp.pushPullStops = 2.0f;
        auto ms2 = pipeline.sampleMicroscopeSlab(mp, 0.5f, 0.5f, 60.0f, 60.0f);
        uint32_t fog0 = 0, fog2 = 0;
        for (const auto& c : ms0.crystals) if (c.exposedFlag == 2u) ++fog0;
        for (const auto& c : ms2.crystals) if (c.exposedFlag == 2u) ++fog2;
        const bool pushPhysicsOk = pushCacheInvalidated &&
                                   (stdPush > stdZero) && (stdZero > stdPull) &&
                                   (grainPush > grainZero) &&
                                   (ms2.exposedCount > ms0.exposedCount) && (fog2 >= fog0);
        std::cout << "  [Push Physics Summary] stdL(-1/0/+2)=" << std::setprecision(4)
                  << stdPull << "/" << stdZero << "/" << stdPush
                  << " | grainRMS(0/+2)=" << grainZero << "/" << grainPush
                  << " | microscope exposed(0/+2)=" << ms0.exposedCount << "/" << ms2.exposedCount
                  << " fog(0/+2)=" << fog0 << "/" << fog2
                  << " cacheMissOnPush=" << pushCacheInvalidated
                  << (pushPhysicsOk ? " [PASS]\n" : " [FAIL]\n");
        if (!pushPhysicsOk) allOk = false;

        std::cout << (allOk ? "[Strata Lab Photochemistry Gates] ALL GATES PASSED!\n"
                            : "[Strata Lab Photochemistry Gates] SOME GATES FAILED!\n");
        return allOk ? 0 : 2;
    }

    // 4. Optional X-Ray 5-stage dump
    if (!dumpXrayPrefix.empty()) {
        const std::pair<agx::XRayStage, const char*> stages[] = {
            {agx::XRayStage::PASS1_LINEAR_RAW, "raw"},
            {agx::XRayStage::PASS1_5_LENS_OPTICS, "lens"},
            {agx::XRayStage::PASS2_HALATION_MAP, "halation"},
            {agx::XRayStage::PASS3_EMULSION_DENSITY, "density"},
            {agx::XRayStage::FINAL, "final"},
        };
        for (const auto& [stage, suffix] : stages) {
            agx::DarkroomParams xp = params;
            xp.xrayStage = stage;
            xp.outputTarget = agx::OutputTarget::DISPLAY_RGBA8;
            auto res = pipeline.render(xp, agx::GpuPriority::FOREGROUND_DARKROOM);
            if (!res.ok) {
                std::cerr << "[ERROR] X-Ray stage " << suffix << " failed: " << res.error << "\n";
                return 1;
            }
            const std::string p = dumpXrayPrefix + "_" + suffix + ".png";
            if (!saveFrameOutput(p, res)) {
                std::cerr << "[ERROR] Failed writing " << p << "\n";
                return 1;
            }
            std::cout << "[AgX CLI] Wrote X-Ray " << suffix << " -> " << p
                      << " (total=" << std::fixed << std::setprecision(2) << res.telemetry.totalMs << " ms)\n";
        }
        return 0;
    }

    // 5. Render Single Frame with optional Progressive Bath or MC Tile Telemetry
    agx::FrameOutput frame{};
    if (useProgressive && params.emulsionMode == agx::EmulsionMode::MONTE_CARLO) {
        frame = pipeline.renderProgressive(
            params,
            agx::GpuPriority::FOREGROUND_DARKROOM,
            [&](const agx::DevelopmentPassEvent& ev, const uint8_t*) {
                std::cout << "  [Bath " << ev.passIndex << "/" << ev.totalPasses << "] "
                          << std::fixed << std::setprecision(1) << (ev.progress01 * 100.0f) << "% "
                          << ev.stageLabel << " | gpu=" << std::setprecision(2) << ev.gpuMs
                          << " ms | crystals=" << ev.cumulativeCrystals << "\n";
            });
    } else {
        std::function<void(const agx::TileProgressEvent&, const uint8_t*)> tileCb;
        if (params.emulsionMode == agx::EmulsionMode::MONTE_CARLO) {
            tileCb = [&](const agx::TileProgressEvent& ev, const uint8_t*) {
                if (ev.completedTiles == 1u || ev.completedTiles == ev.totalTiles || (ev.completedTiles % 16u) == 0u) {
                    std::cout << "  [MC Tile " << ev.completedTiles << "/" << ev.totalTiles << "] rect=("
                              << ev.tileX << "," << ev.tileY << "," << ev.tileW << "x" << ev.tileH
                              << ") gpu=" << std::fixed << std::setprecision(2) << ev.gpuDurationMs << " ms\n";
                }
            };
        }
        frame = pipeline.render(
            params,
            agx::GpuPriority::FOREGROUND_DARKROOM,
            tileCb);
    }

    if (!frame.ok) {
        std::cerr << "[ERROR] render failed: " << frame.error << "\n";
        return 1;
    }

    std::cout << std::fixed << std::setprecision(2)
              << "[AgX CLI] Render OK (" << frame.width << "x" << frame.height << ")\n"
              << "  Pass 1 (Demosaic/ACEScg): " << frame.telemetry.pass1Ms << " ms\n"
              << "  Pass 1.5 (Lens Optics):   " << frame.telemetry.pass1_5Ms << " ms\n"
              << "  Pass 2 (Halation):        " << frame.telemetry.pass2Ms << " ms\n"
              << "  Pass 3 (Emulsion):        " << frame.telemetry.pass3Ms << " ms"
              << " (" << frame.telemetry.gpuSubmitCount << " submit(s), avg "
              << frame.telemetry.avgSubmitMs << " ms/sub, cpl="
              << frame.telemetry.crystalsPerLayer << ", eval="
              << frame.telemetry.evaluatedCrystals << ", lattice="
              << frame.telemetry.totalUniqueCrystals << ")\n"
              << "  Pass 4 (Print/Output):    " << frame.telemetry.pass4Ms << " ms\n"
              << "  Total wall time:          " << frame.telemetry.totalMs << " ms\n";

    if (!saveFrameOutput(outPath, frame)) {
        std::cerr << "[ERROR] Failed to write output: " << outPath << "\n";
        return 1;
    }
    std::cout << "[AgX CLI] Saved -> " << outPath << "\n";
    return 0;
}

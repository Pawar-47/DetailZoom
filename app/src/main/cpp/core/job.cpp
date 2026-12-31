#include "job.h"

#include <fstream>
#include <map>
#include <sstream>

namespace dz {

namespace {

std::string trim(const std::string& s) {
    size_t a = 0;
    while (a < s.size() && (s[a] == ' ' || s[a] == '\t' || s[a] == '\r' || s[a] == '\n')) ++a;
    size_t b = s.size();
    while (b > a && (s[b - 1] == ' ' || s[b - 1] == '\t' || s[b - 1] == '\r' || s[b - 1] == '\n')) --b;
    return s.substr(a, b - a);
}

std::vector<double> splitDoubles(const std::string& value) {
    std::vector<double> out;
    std::stringstream ss(value);
    std::string item;
    while (std::getline(ss, item, ',')) {
        try {
            out.push_back(std::stod(trim(item)));
        } catch (...) {
            out.push_back(0.0);
        }
    }
    return out;
}

bool parseInt(const std::map<std::string, std::string>& kv, const std::string& key, int& out) {
    auto it = kv.find(key);
    if (it == kv.end()) return false;
    try {
        out = std::stoi(it->second);
        return true;
    } catch (...) {
        return false;
    }
}

bool parseDoubleValue(const std::map<std::string, std::string>& kv, const std::string& key, double& out) {
    auto it = kv.find(key);
    if (it == kv.end()) return false;
    try {
        out = std::stod(it->second);
        return std::isfinite(out);
    } catch (...) {
        return false;
    }
}

} // namespace

bool parseJobFile(const std::string& path, Job& job, std::string& error) {
    std::ifstream in(path);
    if (!in) {
        error = "Cannot open job file: " + path;
        return false;
    }
    std::map<std::string, std::string> kv;
    std::string line;
    while (std::getline(in, line)) {
        if (line.empty() || line[0] == '#') continue;
        size_t eq = line.find('=');
        if (eq == std::string::npos) continue;
        std::string key = trim(line.substr(0, eq));
        std::string value = trim(line.substr(eq + 1));
        if (!key.empty()) kv[key] = value;
    }

    job = Job();
    parseInt(kv, "version", job.version);
    job.format = kv.count("format") ? kv["format"] : "";
    int frameCount = 0;
    if (!parseInt(kv, "frame.count", frameCount) || frameCount <= 0) {
        error = "Job has no frames";
        return false;
    }
    if (frameCount > 24) {
        error = "Too many frames in job";
        return false;
    }
    job.frames.resize(frameCount);
    for (int i = 0; i < frameCount; ++i) {
        JobFrame& f = job.frames[i];
        std::string base = "frame." + std::to_string(i) + ".";
        auto get = [&](const std::string& suffix) -> std::string {
            auto it = kv.find(base + suffix);
            return it == kv.end() ? "" : it->second;
        };
        f.file = get("file");
        try {
            f.width = std::stoi(get("width"));
            f.height = std::stoi(get("height"));
        } catch (...) {
            error = "Frame " + std::to_string(i) + " has invalid dimensions";
            return false;
        }
        if (f.file.empty() || f.width <= 0 || f.height <= 0) {
            error = "Frame " + std::to_string(i) + " is incomplete";
            return false;
        }
        try {
            if (!get("timestamp").empty()) f.timestampNs = std::stoll(get("timestamp"));
        } catch (...) {
            f.timestampNs = 0;
        }
        auto doubles = [&](const std::string& suffix, std::initializer_list<double> defaults) {
            std::vector<double> v = splitDoubles(get(suffix));
            std::vector<double> out(defaults);
            for (size_t k = 0; k < out.size() && k < v.size(); ++k) out[k] = v[k];
            return out;
        };
        auto wb = doubles("wb", {1, 1, 1, 1});
        for (int k = 0; k < 4; ++k) f.wb[k] = wb[k];
        auto ccm = doubles("ccm", {1, 0, 0, 0, 1, 0, 0, 0, 1});
        for (int k = 0; k < 9; ++k) f.ccm[k] = ccm[k];
        auto black = doubles("black", {0, 0, 0, 0});
        for (int k = 0; k < 4; ++k) f.black[k] = black[k];
        if (!parseDoubleValue(kv, base + "exposureNs", f.exposureNs)) f.exposureNs = 0.0;
        if (!parseDoubleValue(kv, base + "iso", f.iso)) f.iso = 0.0;
        if (!parseDoubleValue(kv, base + "focusDistance", f.focusDistance)) f.focusDistance = 0.0;
        if (!parseDoubleValue(kv, base + "white", f.white)) f.white = 65535.0;
        parseInt(kv, base + "cfa", f.cfa);
    }

    parseInt(kv, "crop.x", job.cropX);
    parseInt(kv, "crop.y", job.cropY);
    parseInt(kv, "crop.width", job.cropW);
    parseInt(kv, "crop.height", job.cropH);
    parseInt(kv, "maxOutputPixels", job.maxOutputPixels);
    parseInt(kv, "maxFrames", job.maxFrames);
    parseDoubleValue(kv, "desiredScale", job.desiredScale);
    if (kv.count("mode")) job.mode = kv["mode"];
    int ai = 0;
    parseInt(kv, "ai.enabled", ai);
    job.aiEnabled = ai != 0;
    if (!parseDoubleValue(kv, "ai.alpha", job.aiAlpha)) job.aiAlpha = 0.35;
    if (kv.count("ai.param")) job.aiParam = kv["ai.param"];
    if (kv.count("ai.bin")) job.aiBin = kv["ai.bin"];

    if (job.format != "raw" && job.format != "yuv") {
        error = "Unsupported frame format: " + job.format;
        return false;
    }
    if (job.frames[0].width <= 0 || job.frames[0].height <= 0) {
        error = "Invalid frame dimensions";
        return false;
    }
    for (const auto& f : job.frames) {
        if (f.width != job.frames[0].width || f.height != job.frames[0].height) {
            error = "Frames must share dimensions";
            return false;
        }
    }
    if (job.cropW <= 0) job.cropW = job.frames[0].width;
    if (job.cropH <= 0) job.cropH = job.frames[0].height;
    if (job.cropX < 0) job.cropX = 0;
    if (job.cropY < 0) job.cropY = 0;
    if (job.cropX + job.cropW > job.frames[0].width) job.cropW = job.frames[0].width - job.cropX;
    if (job.cropY + job.cropH > job.frames[0].height) job.cropH = job.frames[0].height - job.cropY;
    if (job.cropW <= 0 || job.cropH <= 0) {
        error = "Crop is outside frame";
        return false;
    }
    if (job.maxOutputPixels <= 0) job.maxOutputPixels = 12'000'000;
    job.maxOutputPixels = std::min(job.maxOutputPixels, 40'000'000);
    if (!(job.desiredScale > 0.1)) job.desiredScale = 2.0;
    job.desiredScale = std::min(4.0, std::max(0.25, job.desiredScale));
    if (job.maxFrames <= 0) job.maxFrames = 12;
    job.aiAlpha = std::max(0.0, std::min(0.75, job.aiAlpha));
    return true;
}

} // namespace dz

#include <cstdio>
#include <iostream>
#include <string>

#include "pipeline.h"

int main(int argc, char** argv) {
    if (argc < 2) {
        std::fprintf(stderr, "usage: detailzoom_cli <job.txt>\n");
        return 2;
    }
    dz::ProgressFn progress = [](const std::string& stage, float frac) {
        std::fprintf(stderr, "[%5.1f%%] %s\n", frac * 100.0f, stage.c_str());
    };
    dz::ProcessOutcome outcome = dz::runPipeline(argv[1], progress);
    for (const auto& kv : outcome.diag.items) {
        std::printf("%s=%s\n", kv.first.c_str(), kv.second.c_str());
    }
    if (!outcome.ok) {
        std::fprintf(stderr, "ERROR: %s\n", outcome.error.c_str());
        return 1;
    }
    return 0;
}

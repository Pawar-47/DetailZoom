#pragma once

#include "common.h"
#include "job.h"

namespace dz {

struct ProcessOutcome {
    bool ok = false;
    std::string error;
    int outW = 0;
    int outH = 0;
    Diag diag;
};

ProcessOutcome runPipeline(const std::string& jobPath, const ProgressFn& progress);

} // namespace dz

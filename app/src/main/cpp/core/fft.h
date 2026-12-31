#pragma once

#include "common.h"

namespace dz {

// Estimates the translation (dx, dy) in guide pixels such that frame(q) ~= ref(q - d),
// i.e. the warp mapping reference coordinates to frame coordinates is q = p + d.
// Returns false on degenerate input. Internally works on a downsampled windowed image.
bool phaseCorrelationShift(const FloatImage& ref, const FloatImage& frame, double& dx, double& dy,
                           double& confidence);

} // namespace dz

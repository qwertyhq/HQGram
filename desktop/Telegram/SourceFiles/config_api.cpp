// The only file that knows the 'api_id' and 'api_hash'. The header is written
// by CMake to the build folder.
#include "config_api_values.h"

extern const int ApiId;
extern const char * const ApiHash;

const int ApiId = HQGRAM_API_ID;
const char * const ApiHash = HQGRAM_API_HASH;

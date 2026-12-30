#include "llama_backend_shared.h"
#include "llama.h"
#include <mutex>
extern "C" void unoone_llama_backend_init() { static std::once_flag once; std::call_once(once, [] { llama_backend_init(); }); }

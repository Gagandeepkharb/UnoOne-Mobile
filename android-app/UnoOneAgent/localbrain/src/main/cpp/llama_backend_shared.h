#pragma once
// One process-wide initializer shared by Owl and text; no per-model shutdown.
extern "C" void unoone_llama_backend_init();

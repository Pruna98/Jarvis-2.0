package com.jarvis.ai

/** A completed model transfer failed a pinned size, checksum or GGUF validation. */
internal class ModelIntegrityException(message: String) : Exception(message)

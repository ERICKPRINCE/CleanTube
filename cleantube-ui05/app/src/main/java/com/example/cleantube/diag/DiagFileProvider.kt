package com.example.cleantube.diag

import androidx.core.content.FileProvider

/**
 * Hands the shared report to the share sheet. It is a subclass, not the stock FileProvider, so a library that declares its own
 * FileProvider can never collide with it when the manifests are merged.
 */
class DiagFileProvider : FileProvider()

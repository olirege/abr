package com.example.processor

import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSFile

class FailingProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        FailingProcessor(environment)
}

class FailingProcessor(
    private val environment: SymbolProcessorEnvironment,
) : SymbolProcessor {
    override fun process(resolver: Resolver): List<KSAnnotated> {
        resolver.getNewFiles().forEach { file: KSFile ->
            if (file.fileName == "Broken.kt") {
                val node = file.declarations.firstOrNull() ?: file
                environment.logger.error("abr fixture: deliberate KSP failure", node)
            }
        }
        return emptyList()
    }
}

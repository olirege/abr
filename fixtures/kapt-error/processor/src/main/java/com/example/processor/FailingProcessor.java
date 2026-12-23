package com.example.processor;

import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.annotation.processing.SupportedSourceVersion;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;

@SupportedAnnotationTypes("com.example.processor.Fail")
@SupportedSourceVersion(SourceVersion.RELEASE_17)
public class FailingProcessor extends AbstractProcessor {
    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        for (Element element : roundEnv.getElementsAnnotatedWith(Fail.class)) {
            processingEnv.getMessager().printMessage(
                Diagnostic.Kind.ERROR,
                "abr fixture: deliberate KAPT failure",
                element
            );
        }
        return true;
    }
}

package com.crisislens.engine

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

// If litertlm is not available at compile time, we might need to catch NoClassDefFoundError.
// We'll import assuming the user's environment will provide the AAR or maven dependency.
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Backend

class StandaloneEngine {
    
    private val SYSTEM_PROMPT = """You are an emergency scene analyzer for disaster responders. 
Analyze the provided image and return ONLY a JSON object. 
No explanation. No markdown. No preamble. Raw JSON only.

Use EXACTLY this schema — no other fields:
{"type":"<flood|fire|injury|blockage|structural|hazmat>","sev":"<low|med|high|crit>","inj":<integer>,"desc":"<60 chars max>","act":"<40 chars max>","conf":"<low|med|high>"}

Rules:
- type must be exactly one of: flood, fire, injury, blockage, structural, hazmat
- sev must be exactly one of: low, med, high, crit
- inj is an integer, 0 if no injuries visible
- conf reflects your confidence in reading this image
- desc max 60 characters
- act max 40 characters
- Do NOT include a loc field
- Return ONLY the JSON. Nothing else.

Example correct output:
{"type":"flood","sev":"crit","inj":2,"desc":"Road submerged 3ft","act":"avoid south entry","conf":"high"}"""

    suspend fun analyzeImage(
        context: Context,
        imageUri: Uri,
        modelPath: String,
        lat: Double? = null,
        lng: Double? = null
    ): AnalysisResult = withContext(Dispatchers.IO) {
        try {
            // First, copy the image Uri to a temporary file because LiteRT-LM expects a path
            val tempImgFile = File(context.cacheDir, "inference_img.jpg")
            context.contentResolver.openInputStream(imageUri)?.use { input ->
                FileOutputStream(tempImgFile).use { output ->
                    input.copyTo(output)
                }
            }

            val imgPath = tempImgFile.absolutePath

            // Main LLM runs on CPU (best performance on most devices for this model).
            // Vision encoder runs on GPU for faster image feature extraction.
            val engineConfig = EngineConfig(
                modelPath = modelPath,
                backend = Backend.CPU(),
                visionBackend = Backend.GPU()
            )

            Engine(engineConfig).use { engine ->
                engine.initialize()

                val conversationConfig = ConversationConfig(
                    systemInstruction = Contents.of(SYSTEM_PROMPT)
                )

                engine.createConversation(conversationConfig).use { conversation ->
                    val response = conversation.sendMessage(
                        Contents.of(
                            Content.ImageFile(imgPath),
                            Content.Text("Analyze this emergency scene.")
                        )
                    )

                    val rawJson = response.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                    val enforcedJson = Enforcer.enforce200Bytes(rawJson, lat, lng)
                    val bytes = enforcedJson.toByteArray(Charsets.UTF_8).size

                    AnalysisResult.Success(enforcedJson, bytes)
                }
            }
        } catch (e: Exception) {
            AnalysisResult.Error(e.message ?: "Offline inference failed")
        }
    }
}

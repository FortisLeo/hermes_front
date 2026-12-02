package com.rishitgoklani.hermes_front_mobile.data.vision

import android.graphics.BitmapFactory
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.rishitgoklani.hermes_front_mobile.domain.memory.IdleResource
import com.rishitgoklani.hermes_front_mobile.domain.memory.MemoryPressure
import com.rishitgoklani.hermes_front_mobile.domain.memory.Trimmable
import com.rishitgoklani.hermes_front_mobile.domain.vision.DetectedObject
import com.rishitgoklani.hermes_front_mobile.domain.vision.ImageTextReader
import com.rishitgoklani.hermes_front_mobile.domain.vision.ObjectRecognizer
import com.rishitgoklani.hermes_front_mobile.domain.vision.ObjectScene
import com.rishitgoklani.hermes_front_mobile.domain.vision.TextBox
import com.rishitgoklani.hermes_front_mobile.domain.vision.TextRead
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(it) }.addOnFailureListener { c.resumeWithException(it) }
}

private fun image(jpeg: ByteArray): InputImage {
    val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: error("could not decode frame")
    return InputImage.fromBitmap(bmp, 0)
}

/** On-device OCR (ML Kit Latin text recognition, no network). */
class MlKitTextReader(scope: CoroutineScope) : ImageTextReader, Trimmable {
    /** The recognizer holds native memory: closed after [IDLE_MS] without use and when the app is hidden, reopened on the next scan. */
    private val client = IdleResource(scope, IDLE_MS) { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    override fun trim(pressure: MemoryPressure) = client.trim(pressure)
    override suspend fun read(jpeg: ByteArray): TextRead {
        val img = image(jpeg)
        val t = client.use { it.process(img).await() }
        val lines = t.textBlocks.flatMap { it.lines }.mapNotNull { l -> l.boundingBox?.let { TextBox(l.text, it.left, it.top, it.right, it.bottom) } }
        return TextRead(t.text, lines)
    }
    private companion object { const val IDLE_MS = 120_000L }
}

/** On-device object detection (multiple objects, coarse category) plus whole-frame image labels (ML Kit). */
class MlKitObjectRecognizer(scope: CoroutineScope) : ObjectRecognizer, Trimmable {
    private val detector = IdleResource(scope, IDLE_MS) { ObjectDetection.getClient(ObjectDetectorOptions.Builder().setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE).enableMultipleObjects().enableClassification().build()) }
    private val labeler = IdleResource(scope, IDLE_MS) { ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.6f).build()) }
    override fun trim(pressure: MemoryPressure) { detector.trim(pressure); labeler.trim(pressure) }
    override suspend fun recognize(jpeg: ByteArray): ObjectScene {
        val img = image(jpeg)
        val objects = detector.use { d -> d.process(img).await() }.map { o -> val l = o.labels.maxByOrNull { it.confidence }; DetectedObject(l?.text ?: "object", l?.confidence ?: 0f) }
        val labels = labeler.use { l -> l.process(img).await() }.map { DetectedObject(it.text, it.confidence) }.sortedByDescending { it.confidence }
        return ObjectScene(objects, labels)
    }
    private companion object { const val IDLE_MS = 120_000L }
}

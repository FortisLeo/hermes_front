package com.rishitgoklani.hermes_front_mobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.eval.EvalProfile
import com.rishitgoklani.hermes_front_mobile.domain.eval.Injection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Debug builds only (declared in app/src/debug): switches eval mode from adb.
 *   am broadcast -n <pkg>/.EvalReceiver -a <pkg>.EVAL_START --es profile dry|ui [--es inject '[{"tool":"x","nth":1,"status":"failed","message":"m"}]']
 *   am broadcast -n <pkg>/.EvalReceiver -a <pkg>.EVAL_STOP
 *   am broadcast -n <pkg>/.EvalReceiver -a <pkg>.EVAL_DUMP     (writes files/eval/calls.jsonl: adb shell su -c 'cat /data/data/<pkg>/files/eval/calls.jsonl')
 * START clears the record and turns eval mode on; the app also writes the dump on STOP.
 */
class EvalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val mode = (context.applicationContext as DeskbotApp).container.evalMode
        when (intent.action?.substringAfterLast('.')) {
            "EVAL_START" -> {
                val injections = runCatching {
                    (Json.parseToJsonElement(intent.getStringExtra("inject") ?: "[]") as JsonArray).map {
                        val o = it.jsonObject
                        Injection(o["tool"]!!.jsonPrimitive.content, o["nth"]!!.jsonPrimitive.content.toInt(), ActionResult(o["status"]?.jsonPrimitive?.content ?: "failed", o["message"]?.jsonPrimitive?.content ?: "injected failure"))
                    }
                }.getOrDefault(emptyList())
                mode.start(EvalProfile.parse(intent.getStringExtra("profile")), injections)
            }
            "EVAL_STOP" -> { dump(context, mode.jsonl()); mode.stop() }
            "EVAL_DUMP" -> dump(context, mode.jsonl())
        }
        resultData = if (mode.active) "eval on (${mode.profile.name.lowercase()}), ${mode.calls().size} calls" else "eval off, ${mode.calls().size} calls"
    }

    private fun dump(context: Context, text: String) {
        val f = File(context.filesDir, "eval/calls.jsonl"); f.parentFile?.mkdirs(); f.writeText(text)
        f.setReadable(true, false)
    }
}

package com.prudii.mail.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.Base64
import java.io.ByteArrayOutputStream

/** Made-up mails, each with one of the things that go wrong on a phone. */
internal object TestMails {
    /** A picture with known colours: blue sky, yellow sun, green ground. */
    private fun picture(width: Int, height: Int): String {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        with(Canvas(bitmap)) {
            paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), 0xFF2F80ED.toInt(), 0xFFBFE1FF.toInt(), Shader.TileMode.CLAMP)
            drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.shader = null
            paint.color = 0xFFFFD23F.toInt()
            drawCircle(width * .78f, height * .3f, height * .16f, paint)
            paint.color = 0xFF2E9E5B.toInt()
            drawOval(-width * .2f, height * .65f, width * 1.2f, height * 1.6f, paint)
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** Tables of 600 px in each other, two columns, a button in the colour of the brand, one long address. */
    val newsletter by lazy {
        """<html><body bgcolor="#f2f2f2" style="margin:0"><table width="100%" bgcolor="#f2f2f2" cellpadding="0" cellspacing="0"><tr><td align="center">
        <table width="600" bgcolor="#ffffff" cellpadding="0" cellspacing="0" style="width:600px"><tr><td style="background:#0b6e4f;color:#ffffff;padding:20px;font:bold 24px Arial">Gartenpost</td></tr>
        <tr><td><img src="${picture(600, 260)}" width="600" height="260" style="display:block" alt="Garten"></td></tr>
        <tr><td style="padding:24px;font:16px/24px Arial;color:#333333"><h1 style="font-size:26px;color:#111111;margin:0 0 12px">Der Frühling kommt</h1>
        Unsere neuen Saaten sind da. Bis Sonntag bekommst du zwei Tüten zum Preis von einer. 🌱<br><br>
        <table cellpadding="0" cellspacing="0"><tr><td bgcolor="#e4572e" style="border-radius:6px;padding:12px 24px"><a href="https://shop.example.test/saaten" style="color:#ffffff;text-decoration:none;font-weight:bold">Zu den Saaten</a></td></tr></table></td></tr>
        <tr><td style="padding:0 12px"><table width="576" cellpadding="0" cellspacing="0"><tr>
        <td width="288" valign="top" style="padding:12px;font:14px/20px Arial;color:#555555"><img src="${picture(264, 160)}" width="264" height="160"><br><b>Tomaten</b><br>Alte Sorten, sonnig und süß.</td>
        <td width="288" valign="top" style="padding:12px;font:14px/20px Arial;color:#555555"><img src="${picture(264, 160)}" width="264" height="160"><br><b>Kräuter</b><br>Für Balkon und Küche.</td></tr></table></td></tr>
        <tr><td style="padding:24px;font:12px/18px Arial;color:#888888">Im Browser: https://shop.example.test/newsletter/2026/fruehling?empfaenger=0000000000000000000000000000000000</td></tr>
        </table></td></tr></table></body></html>"""
    }

    val light = """<style>.box{max-width:560px;margin:0 auto;background:#ffffff;border:1px solid #e5e7eb;border-radius:8px;padding:20px}.code{background:#f3f4f6;font-size:28px;letter-spacing:6px;text-align:center;padding:16px}</style>
        <div class="box"><h2 style="color:#1d4ed8">Dein Code</h2><p>Hallo Mia,</p><p>mit diesem Code meldest du dich an. Er gilt zehn Minuten.</p>
        <p class="code">482 193</p><p style="color:#6b7280">Du hast nichts angefragt? Dann lösche diese Mail. Mehr steht in der <a href="https://hilfe.example.test/">Hilfe</a>.</p></div>"""

    /** Dark by itself, with the ground on the body. */
    val dark by lazy {
        """<html><body style="background-color:#0f172a;color:#e2e8f0;font-family:Arial"><table width="640" align="center" style="background:#1e293b"><tr><td style="padding:24px">
        <h1 style="color:#38bdf8">Nachtprogramm</h1><p>Heute Abend spielen drei Bands im Hof. Einlass ist um acht.</p><img src="${picture(560, 220)}" width="560" height="220">
        <p><a href="https://hof.example.test/karten" style="background:#38bdf8;color:#0f172a;padding:12px 20px;border-radius:6px;display:inline-block">Karten holen</a></p></td></tr></table></body></html>"""
    }

    const val PLAIN = "Hallo Mia,\n\ndie Fahrkarten liegen bereit und wir treffen uns am Samstag um neun am\nGleis vier. Bring bitte etwas zu essen mit, denn der Zug hat keinen\n" +
        "Speisewagen. Der Fahrplan steht auf https://bahn.example.test/plan?tag=samstag\n\n- Regenjacke\n- Wanderschuhe\n\nFragen? Schreib an reise@example.test.\n\n" +
        "Am 3. Mai 2026 um 18:04 schrieb Mia:\n> Wann genau fahren wir los? Und brauche ich eine Platzkarte?\n>> Ich buche heute Abend.\n\n-- \nJona Beispiel\nWandergruppe Nord"

    val replies = """<div dir="ltr">Passt, dann bis Montag!<div><br></div><div>Viele Grüße<br>Jona</div></div><br><div class="gmail_quote"><div class="gmail_attr">Am 4. Mai 2026 um 09:12 schrieb Mia:<br></div>
        <blockquote class="gmail_quote" style="margin:0 0 0 .8ex;border-left:1px solid rgb(204,204,204);padding-left:1ex"><div style="color:#000000">Montag um zehn geht bei mir. Den Raum habe ich gebucht.</div><br>
        <div>Von: Jona &lt;jona@example.test&gt;<br>Gesendet: Sonntag</div><blockquote style="margin:0 0 0 .8ex;border-left:1px solid rgb(204,204,204);padding-left:1ex"><p style="font-family:Calibri;font-size:11pt;color:#1f3864">Wann passt es dir? Ich habe am Montag und am Dienstag Zeit.</p></blockquote></blockquote></div>"""
}

package com.taigashinohara.amateurmusic.app

import android.app.AlertDialog
import android.graphics.Typeface
import com.taigashinohara.amateurmusic.ui.Ui

/** Dialog buttons in the app palette: the confirming one in bold text
 *  color, the way out in gray. Their words say what they do; red is not used
 *  here (it means sound). */
fun AlertDialog.styleDialogButtons() {
    getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
        setTextColor(Ui.TEXT)
        setTypeface(typeface, Typeface.BOLD)
    }
    getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(Ui.MUTED)
    getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(Ui.TEXT)
}

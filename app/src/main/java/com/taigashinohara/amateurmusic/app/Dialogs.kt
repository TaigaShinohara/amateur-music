package com.taigashinohara.amateurmusic.app

import android.app.AlertDialog
import android.graphics.Typeface
import com.taigashinohara.amateurmusic.ui.Ui

/** Dialog buttons in the app palette: red confirm, gray cancel/neutral.
 *  The confirm label uses the deeper text-red for contrast (DR-02). */
fun AlertDialog.styleDialogButtons() {
    getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
        setTextColor(Ui.ACCENT_TEXT)
        setTypeface(typeface, Typeface.BOLD)
    }
    getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(Ui.MUTED)
    getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(Ui.ACCENT_TEXT)
}

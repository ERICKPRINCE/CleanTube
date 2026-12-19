package com.example.cleantube.diag

/**
 * Things only the app's main screen can do, offered to the debug tools without the tools holding on to the screen.
 * The screen sets a hook when it opens and clears it when it closes.
 */
object DiagActions {
    /** Ends the web page's process after a delay and returns what to tell the person; null while no screen is open. */
    @Volatile
    var crashWebProcess: (() -> String)? = null
}

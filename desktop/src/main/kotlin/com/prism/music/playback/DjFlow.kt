package com.prism.music.playback

import com.prism.music.R
import com.prism.music.tr

// Desktop stand-in for the one setting value in the phone's playback/DjSequencer.kt (the DJ sequencer itself needs the
// phone's key detection, not on the desktop yet). Settings.kt stores it by name; the entries and labels are the phone's.

/** How a DJ set's energy should go: level, rising to a peak, or settling down. */
enum class DjFlow(val label: String) { STEADY(tr(R.string.steady)), BUILD(tr(R.string.build_up)), WIND_DOWN(tr(R.string.wind_down)) }

package desktop.signin

/**
 * The sign-in page's words, in one place so they can move to strings.xml when the desktop gets translations (as
 * AboutStrings). Some are also said to the phone over Prism Connect: those show on the phone as they are.
 */
object SignInStrings {
    const val SIGN_IN = "Sign in"
    const val TITLE = "Bring your YouTube Music"
    const val INTRO = "Your likes, playlists and history. The sign-in stays on this computer, sealed for your Windows " +
        "account; Prism has no server."

    const val FROM_PHONE = "From your phone"
    const val FROM_PHONE_HOW = "Scan this with your phone's camera and open it in Prism, then say yes to sending the sign-in."
    const val OR_ENTER = "Code %s"
    const val LINK = "Or open this link on the phone:"
    const val COPY_LINK = "Copy link"
    const val COPIED = "Copied"
    const val PHONE_VERSION = "Your phone needs a Prism version that can send its sign-in to a computer."
    const val NO_NETWORK = "This computer isn't on a network the phone can reach. Use a backup file instead."
    const val PORT_BUSY = "Prism couldn't listen for the phone here. Use a backup file instead."
    const val WAITING = "Waiting for your phone…"
    const val PAIRED_WITH = "Paired with %s. Waiting for the sign-in…"

    const val FROM_BACKUP = "From a backup file"
    const val FROM_BACKUP_HOW = "Pick a backup made on your phone (Settings › Backup & about, with Accounts ticked). " +
        "Only its sign-in is used."
    const val CHOOSE_FILE = "Choose file"
    const val PICK_TITLE = "Pick a Prism backup"
    const val NO_SIGN_IN = "This backup has no sign-in in it"
    const val NOT_A_BACKUP = "That isn't a Prism backup"
    const val COULD_NOT_SAVE = "Prism couldn't keep the sign-in on this computer"

    const val SIGNED_IN = "Signed in"
    const val SIGNED_IN_AS = "Signed in as %s"
    const val SIGN_OUT = "Sign out"
    const val SIGN_OUT_NOTE = "Signing out removes the sign-in from this computer."
    const val ACCOUNT = "Your account"

    // Said to the phone (shown there as they are).
    /** A phone whose Prism can't send a sign-in to a computer yet (it says no kind in its hello). */
    const val PHONE_TOO_OLD = "To sign in this computer, update Prism on your phone first"
    const val ONLY_SIGN_IN = "This computer only takes a sign-in"
    const val NOT_PAIRING = "%s isn't pairing now: open Sign in on the computer"
    const val TOO_MANY_TRIES = "Too many pairing tries. Wait a minute"
    const val CODE_DIDNT_MATCH = "That code didn't match. Try again"
    const val NOT_PAIRED_ANY_MORE = "%1\$s isn't paired with %2\$s any more"
    const val SIGNED_IN_FROM = "Signed in from %s"
}

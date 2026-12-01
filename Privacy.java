package app.kinet.test;

/** The privacy promises shown inside the app. Keep in step with PRIVACY_POLICY.md. */
final class Privacy {

    private Privacy() {
    }

    static final String SHORT =
            "Your privacy: only the live picture of your screen is sent, only to phones "
                    + "that have your session code, and only while you are sharing. Nothing is "
                    + "saved, nothing goes to the internet, and no files, photos, contacts or "
                    + "messages are copied.";

    static final String TEXT =
            "Trustlink (version 0.4) – privacy policy\n\n"
                    + "1. What is shared\n"
                    + "Only a live picture of your screen, and only after you tap Start sharing "
                    + "and Android's own \"Start now\" button. The helper can also send pointer "
                    + "positions (a dot on your screen). In a meeting, your voice is sent only while "
                    + "your Mic button is on, and your camera picture only while your Camera button is on. "
                    + "Nothing else is sent.\n\n"
                    + "2. Who can see it\n"
                    + "Only phones that type your one-time session code (one helper, or a whole class). "
                    + "You always see how many people are watching. The code is never "
                    + "sent over the network; it is used to lock (encrypt) every picture with "
                    + "128-bit AES-GCM encryption. A phone without the code cannot join "
                    + "or read anything.\n\n"
                    + "3. Where it goes\n"
                    + "On the same Wi-Fi, directly between devices. When someone joins from another "
                    + "network (4G or other Wi-Fi), through the Trustlink internet server. That server "
                    + "only passes along data that is already locked with the room code; it never "
                    + "receives the code, cannot see screens, cameras or voices, and stores nothing. "
                    + "No data goes to any other company.\n\n"
                    + "4. What is stored\n"
                    + "Nothing. No recordings, no screenshots, no logs, no accounts, no "
                    + "analytics, no ads, no tracking. Pictures are shown and then discarded.\n\n"
                    + "5. What is never touched\n"
                    + "Your files, photos, contacts, messages, SMS/OTPs and location. "
                    + "The app does not even ask for these permissions. The microphone and camera are "
                    + "used only in meetings, only while you turn them on. Banking "
                    + "and UPI apps that protect their screens appear black.\n\n"
                    + "6. Remote control\n"
                    + "Phones can never be controlled by others. A computer can be controlled only "
                    + "after its owner clicks Allow, only by that one person, and a red Stop bar "
                    + "stays on its screen the whole time.\n\n"
                    + "7. You stay in control\n"
                    + "Android shows a notification for the whole session. Tap Stop in the "
                    + "notification or the app at any time. A new code is made for every "
                    + "session, so old codes stop working.\n\n"
                    + "8. Safety tip\n"
                    + "Only share your code with someone you know and trust, who is with you or "
                    + "on your home Wi-Fi. Never share it with a caller who says they are from "
                    + "a bank, police or a company.";
}

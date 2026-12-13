package app.deckhome;

import android.app.admin.DeviceAdminReceiver;

/** Device admin with only the force-lock policy, so Deck Home can lock the phone. */
public class AdminReceiver extends DeviceAdminReceiver { }

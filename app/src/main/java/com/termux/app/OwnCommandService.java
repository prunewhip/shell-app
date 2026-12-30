package com.termux.app;

/**
 * {@link RunCommandService} for this app's own screens (Vox, the Linux screen). It is not exported, so no other app
 * can reach it, and "allow-external-apps" can stay off for the one that is.
 */
public final class OwnCommandService extends RunCommandService {
}

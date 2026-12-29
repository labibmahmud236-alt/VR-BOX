package com.vrbox.player.browser;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebExtensionController;

/**
 * Grants the prompts that the in-VR extension manager raises. The user starts every install
 * from an explicit button press inside VR, so there is no separate confirmation dialog.
 */
public class AllowPromptDelegate implements WebExtensionController.PromptDelegate {
    @Override
    public GeckoResult<WebExtension.PermissionPromptResponse> onInstallPromptRequest(
            WebExtension extension, String[] permissions, String[] origins) {
        return GeckoResult.fromValue(new WebExtension.PermissionPromptResponse(Boolean.TRUE, Boolean.TRUE));
    }

    @Override
    public GeckoResult<AllowOrDeny> onUpdatePrompt(
            WebExtension current, WebExtension updated, String[] permissions, String[] origins) {
        return GeckoResult.allow();
    }

    @Override
    public GeckoResult<AllowOrDeny> onOptionalPrompt(
            WebExtension extension, String[] permissions, String[] origins) {
        return GeckoResult.allow();
    }
}

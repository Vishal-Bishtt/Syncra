package com.syncra.ui.components;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import javafx.application.Application;
import javafx.scene.control.ToggleButton;

/**
 * Toggle button switching between AtlantaFX Primer Dark and Primer Light themes at runtime.
 */
public final class ThemeToggle extends ToggleButton {

    public ThemeToggle() {
        setSelected(true);
        updateLabel(true);

        selectedProperty().addListener((obs, oldVal, dark) -> {
            if (dark) {
                Application.setUserAgentStylesheet(new PrimerDark().getUserAgentStylesheet());
            } else {
                Application.setUserAgentStylesheet(new PrimerLight().getUserAgentStylesheet());
            }
            updateLabel(dark);
        });
    }

    private void updateLabel(boolean dark) {
        setText(dark ? "Light Mode" : "Dark Mode");
    }
}

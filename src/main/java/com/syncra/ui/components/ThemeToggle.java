package com.syncra.ui.components;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import javafx.application.Application;
import javafx.scene.Parent;
import javafx.scene.control.ToggleButton;

import java.util.Objects;

/**
 * Sharp Swiss-style toggle switching between Swiss Light (default) and Swiss Dark themes.
 */
public final class ThemeToggle extends ToggleButton {

    private static final String DARK_CLASS = "swiss-dark";

    public ThemeToggle(Parent rootNode) {
        Objects.requireNonNull(rootNode, "rootNode must not be null");
        getStyleClass().add("swiss-btn");
        setSelected(false);
        updateLabel(false);

        selectedProperty().addListener((obs, oldVal, dark) -> {
            if (dark) {
                Application.setUserAgentStylesheet(new PrimerDark().getUserAgentStylesheet());
                if (!rootNode.getStyleClass().contains(DARK_CLASS)) {
                    rootNode.getStyleClass().add(DARK_CLASS);
                }
            } else {
                Application.setUserAgentStylesheet(new PrimerLight().getUserAgentStylesheet());
                rootNode.getStyleClass().remove(DARK_CLASS);
            }
            updateLabel(dark);
        });
    }

    private void updateLabel(boolean dark) {
        setText(dark ? "LIGHT" : "DARK");
    }
}

package com.ggbond.launcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Supported field types: text, number, multiline, file, files, checkbox, select. */
public final class PluginUiField {
    public final String id;
    public final String label;
    public final String hint;
    public final String type;
    public final String defaultValue;
    public final boolean required;
    public final List<String> options;

    public PluginUiField(String id, String label, String hint, String type,
                         String defaultValue, boolean required, List<String> options) {
        this.id = clean(id);
        this.label = clean(label);
        this.hint = clean(hint);
        this.type = clean(type).isEmpty() ? "text" : clean(type);
        this.defaultValue = defaultValue == null ? "" : defaultValue;
        this.required = required;
        this.options = Collections.unmodifiableList(new ArrayList<>(
                options == null ? Collections.emptyList() : options));
    }

    private static String clean(String value) { return value == null ? "" : value.trim(); }
}

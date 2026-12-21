package io.github.abdurazaaqmohammed.ui.common.base;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;

import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;

/**
 * Single place for dialog construction. Keeps MaterialAlertDialogBuilder
 * usage and view inflation consistent across features.
 */
public final class BaseDialog {

    private BaseDialog() {
    }

    public static MaterialAlertDialogBuilder builder(@NonNull Context context) {
        return new MaterialAlertDialogBuilder(context) {
            @NonNull
            @Override
            public AlertDialog show() {
                AlertDialog dialog = super.show();
                DialogUtil.applyFullscreenIfCustom(dialog);
                return dialog;
            }
        };
    }

    public static View inflate(@NonNull Context context, @LayoutRes int layout) {
        return LayoutInflater.from(context).inflate(layout, null, false);
    }
}

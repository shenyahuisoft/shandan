package com.shaudan.app;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.ListPopupWindow;
import android.widget.Spinner;

import java.lang.reflect.Field;

/**
 * 下拉弹层高度可限制的 Spinner。
 *
 * 系统 Spinner 的 android:dropDownHeight 在当前实现中不会真正限制弹层高度，
 * 这里通过反射在展开前设置 ListPopupWindow 的高度。
 */
public class BoundedHeightSpinner extends Spinner {

    private int maxDropDownHeightPx;

    public BoundedHeightSpinner(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setMaxDropDownHeightPx(int pixels) {
        this.maxDropDownHeightPx = pixels;
    }

    @Override
    public boolean performClick() {
        applyPopupHeight();
        return super.performClick();
    }

    private void applyPopupHeight() {
        if (maxDropDownHeightPx <= 0) return;
        try {
            Field field = Spinner.class.getDeclaredField("mPopup");
            field.setAccessible(true);
            Object popup = field.get(this);
            if (popup instanceof ListPopupWindow) {
                ((ListPopupWindow) popup).setHeight(maxDropDownHeightPx);
            }
        } catch (Throwable ignored) {
            // 个别 ROM/系统版本字段名可能不同；失败时回退为默认高度。
        }
    }
}


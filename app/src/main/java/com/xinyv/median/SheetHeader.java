package com.xinyv.median;

import android.content.Context;
import android.graphics.Typeface;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The single title bar used by every bottom sheet and full-screen list page.
 *
 * <p>Each panel used to hand-build its own back / title / count / action / close row. That is
 * how the history header ended up a few pixels off the icon baseline while the menu header was
 * fine. One builder keeps every header on the same vertical rhythm and gives count rendering
 * (the muted, slightly smaller "（12）") a single implementation.</p>
 */
final class SheetHeader {

    private final Context context;
    private final LinearLayout row;
    private final TextView titleView;
    private final int countColor;
    private String heading;

    static final class Builder {
        private final Context context;
        private String title = "";
        private float titleSize = 18f;
        private int titleColor;
        private String subtitle = "";
        private float subtitleSize = 12f;
        private int subtitleColor;
        private boolean backVisible;
        private String backDescription = "返回上一级";
        private int actionIcon;
        private String actionDescription = "";
        private boolean closeVisible;
        private String closeDescription = "关闭";
        private int iconSizeDp = 44;
        private int iconTint;
        private int countColor;
        private int paddingLeftDp;
        private int paddingTopDp;
        private int paddingRightDp;
        private int paddingBottomDp;
        private int titleLeftDp;
        private int titleRightDp;

        Builder(Context context) {
            this.context = context;
        }

        Builder title(String value, float sizeSp, int color) {
            title = value == null ? "" : value;
            titleSize = sizeSp;
            titleColor = color;
            return this;
        }

        Builder subtitle(String value, float sizeSp, int color) {
            subtitle = value == null ? "" : value;
            subtitleSize = sizeSp;
            subtitleColor = color;
            return this;
        }

        Builder back(boolean visible, String description) {
            backVisible = visible;
            if (!TextUtils.isEmpty(description)) backDescription = description;
            return this;
        }

        Builder action(int icon, String description) {
            actionIcon = icon;
            actionDescription = description == null ? "" : description;
            return this;
        }

        Builder close(boolean visible, String description) {
            closeVisible = visible;
            if (!TextUtils.isEmpty(description)) closeDescription = description;
            return this;
        }

        Builder iconSize(int sizeDp, int tint) {
            iconSizeDp = sizeDp;
            iconTint = tint;
            return this;
        }

        Builder padding(int leftDp, int topDp, int rightDp, int bottomDp) {
            paddingLeftDp = leftDp;
            paddingTopDp = topDp;
            paddingRightDp = rightDp;
            paddingBottomDp = bottomDp;
            return this;
        }

        Builder titleInsets(int leftDp, int rightDp) {
            titleLeftDp = leftDp;
            titleRightDp = rightDp;
            return this;
        }

        /** Colour of the "（N）" suffix; usually the same muted tone as the subtitle. */
        Builder countColor(int color) {
            countColor = color;
            return this;
        }

        SheetHeader build(View.OnClickListener onBack, View.OnClickListener onAction,
                          View.OnClickListener onClose) {
            return new SheetHeader(this, onBack, onAction, onClose);
        }
    }

    private SheetHeader(Builder builder, View.OnClickListener onBack,
                        View.OnClickListener onAction, View.OnClickListener onClose) {
        context = builder.context;
        countColor = builder.countColor;
        heading = builder.title;

        row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(builder.paddingLeftDp), dp(builder.paddingTopDp),
                dp(builder.paddingRightDp), dp(builder.paddingBottomDp));

        if (builder.backVisible) {
            addIcon(BrowserIconView.BACK, builder.backDescription, builder.iconSizeDp,
                    builder.iconTint, onBack);
        }

        LinearLayout titles = new LinearLayout(context);
        titles.setOrientation(LinearLayout.VERTICAL);

        titleView = new TextView(context);
        titleView.setTag(BrowserCore.SHEET_TAG_PRIMARY);
        titleView.setText(builder.title);
        titleView.setTextColor(builder.titleColor);
        titleView.setTextSize(builder.titleSize);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        titles.addView(titleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (!TextUtils.isEmpty(builder.subtitle)) {
            TextView subtitle = new TextView(context);
            subtitle.setTag(BrowserCore.SHEET_TAG_MUTED);
            subtitle.setText(builder.subtitle);
            subtitle.setTextColor(builder.subtitleColor);
            subtitle.setTextSize(builder.subtitleSize);
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setPadding(0, dp(2), 0, 0);
            titles.addView(subtitle, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.setMargins(dp(builder.titleLeftDp), 0, dp(builder.titleRightDp), 0);
        row.addView(titles, titleParams);

        if (builder.actionIcon != 0) {
            addIcon(builder.actionIcon, builder.actionDescription, builder.iconSizeDp,
                    builder.iconTint, onAction);
        }
        if (builder.closeVisible) {
            addIcon(BrowserIconView.CLOSE, builder.closeDescription, builder.iconSizeDp,
                    builder.iconTint, onClose);
        }
    }

    View view() {
        return row;
    }

    TextView titleView() {
        return titleView;
    }

    /**
     * Renders "历史记录（12）": the heading keeps the bold title style, the bracketed count is
     * muted and slightly smaller. Passing a null/empty count shows the bare heading.
     */
    void setHeading(String value, String count) {
        heading = value == null ? "" : value;
        if (TextUtils.isEmpty(count)) {
            titleView.setText(heading);
            return;
        }
        String combined = heading + "（" + count + "）";
        SpannableString spanned = new SpannableString(combined);
        spanned.setSpan(new RelativeSizeSpan(0.78f), heading.length(), combined.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        spanned.setSpan(new StyleSpan(Typeface.NORMAL), heading.length(), combined.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        spanned.setSpan(new ForegroundColorSpan(countColor), heading.length(), combined.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        titleView.setText(spanned);
    }

    String heading() {
        return heading;
    }

    private void addIcon(int icon, String description, int sizeDp, int tint,
                         View.OnClickListener listener) {
        BrowserIconView view = new BrowserIconView(context, icon);
        view.setContentDescription(description);
        view.setBackground(null);
        view.setTintColor(tint);
        if (listener != null) view.setOnClickListener(listener);
        row.addView(view, new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}

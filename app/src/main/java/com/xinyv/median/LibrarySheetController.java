// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/**
 * Owns the bookmark folder tree and history panels. Behavior and text are identical to the
 * original MainActivity methods; browser state and shared UI primitives arrive through the shared BrowserCore instance.
 */
final class LibrarySheetController {

    private static final int SHEET_ROW_NAVIGATE = 0;
    private static final int SHEET_ROW_ACTION = 1;
    private static final int WHITE = 0xFFFCFCFD;
    private static final int TEXT = 0xFF0A0D12;
    private static final int MUTED = 0xFF6B7280;
    private static final int SURFACE = 0xFFF4F6F8;
    private static final int BLUE = 0xFF3B82F6;
    private static final int DARK_BACKGROUND = 0xFF0A0D12;
    private static final int DARK_CARD = 0xFF161D2B;
    private static final int DARK_TEXT = 0xFFF0F1F3;
    private static final int DARK_MUTED = 0xFF9CA3AF;

    private final BrowserCore core;

    LibrarySheetController(BrowserCore core) { this.core = core; }

    private void toast(String message) { core.toast(message); }
    private int dp(int value) { return core.dp(value); }
    private String hostOf(String url) { return core.hostOf(url); }

    void toggleCurrentBookmark() {
        String url = core.currentPageUrl;
        if (!core.isNetworkPage(url)) {
            toast("当前页面不能收藏");
            return;
        }
        BrowserDataStore.Bookmark existing = core.dataStore.bookmark(url);
        if (existing != null) {
            showBookmarkActions(existing, core.bookmarkFolders == null ? BookmarkFolderStore.ROOT
                    : core.bookmarkFolders.parentForUrl(url));
            return;
        }
        showBookmarkEditor(null, core.webView.getTitle(), url, BookmarkFolderStore.ROOT);
    }

    void showBrowserLibrary() {
        String[] items = new String[] {
                "收藏与文件夹（" + core.dataStore.bookmarks().size() + "）\n自定义网站、重命名与多级文件夹",
                "历史记录（" + core.dataStore.historyCount() + "）\n日期分组、搜索与单条管理",
                "离线页面（" + countOfflinePages() + "）",
                "导出书签备份",
                "导入书签备份",
                "导出加密完整备份",
                "导入加密完整备份"
        };
        int[] icons = new int[] { BrowserIconView.PLUS, BrowserIconView.HISTORY,
                BrowserIconView.STORAGE, BrowserIconView.SHARE, BrowserIconView.STORAGE,
                BrowserIconView.KEY, BrowserIconView.KEY };
        core.chrome().showActionSheet("书签与历史", "本地保存 · 不上传云端", items, icons, null, null, null, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) openBookmarkManager(new Runnable() {
                    @Override public void run() { showBrowserLibrary(); }
                });
                else if (which == 1) showHistoryList("");
                else if (which == 2) core.pageTools().showOfflinePages();
                else if (which == 3) core.siteSettings().beginBackupExport();
                else if (which == 4) core.siteSettings().beginBackupImport();
                else if (which == 5) core.siteSettings().beginFullBackupExport();
                else core.siteSettings().beginFullBackupImport();
            }
        });
    }

    private int countOfflinePages() {
        // Offline page count is owned by the host services; expose through a lightweight call.
        return core.offlinePageCount();
    }

    void showBookmarkList(boolean ignored) { openBookmarkManager(null); }

    void openBookmarkManager(Runnable rootBackAction) {
        core.bookmarkFolderRootBackAction = rootBackAction;
        core.siteSettings().showBookmarkFolder(BookmarkFolderStore.ROOT);
    }

    void showBookmarkActions(final BrowserDataStore.Bookmark item, final String returnFolder) {
        core.chrome().showActionSheet(item.title, item.url,
                new String[] { "打开网站", "编辑名称、网址与文件夹", "删除收藏" },
                new int[] { BrowserIconView.SEARCH, BrowserIconView.SETTINGS, BrowserIconView.CLOSE },
                new int[] { SHEET_ROW_ACTION, SHEET_ROW_NAVIGATE, SHEET_ROW_ACTION }, null,
                new Runnable() { @Override public void run() { core.siteSettings().showBookmarkFolder(returnFolder); } },
                new BrowserCore.SheetHandler() {
                    @Override public void onItem(int which) {
                        if (which == 0) core.startup().loadInput(item.url);
                        else if (which == 1) showBookmarkEditor(item, item.title, item.url,
                                core.bookmarkFolders.parentForUrl(item.url));
                        else confirmDeleteBookmark(item, returnFolder);
                    }
                });
    }

    void confirmDeleteBookmark(final BrowserDataStore.Bookmark item, final String returnFolder) {
        new AlertDialog.Builder(core).setTitle("删除收藏？").setMessage(item.title)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        core.dataStore.removeBookmark(item.url);
                        core.bookmarkFolders.removeUrl(item.url);
                        core.siteSettings().refreshHomeAfterLibraryChange();
                        core.siteSettings().showBookmarkFolder(returnFolder);
                    }
                }).setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { showBookmarkActions(item, returnFolder); }
                }).setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface dialog) { showBookmarkActions(item, returnFolder); }
                }).show();
    }

    void showBookmarkEditor(final BrowserDataStore.Bookmark existing, String initialTitle,
                                    String initialUrl, final String initialFolder) {
        final EditText title = new EditText(core);
        title.setHint("名称"); title.setSingleLine(true); title.setText(initialTitle == null ? "" : initialTitle);
        final EditText url = new EditText(core);
        url.setHint("网址，例如 example.com"); url.setSingleLine(true); url.setText(initialUrl == null ? "" : initialUrl);
        final String[] selectedFolder = new String[] { core.bookmarkFolders.folder(initialFolder) == null ? BookmarkFolderStore.ROOT : initialFolder };
        final Button folder = new Button(core);
        folder.setAllCaps(false); folder.setText("保存位置：" + core.bookmarkFolders.path(selectedFolder[0]));
        LinearLayout fields = new LinearLayout(core);
        fields.setOrientation(LinearLayout.VERTICAL); fields.setPadding(dp(18), 0, dp(18), 0);
        fields.addView(title); fields.addView(url); fields.addView(folder);
        folder.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showBookmarkFolderPicker(selectedFolder, folder); }
        });
        final AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle(existing == null ? "新建收藏网站" : "编辑收藏")
                .setView(fields).setPositiveButton("保存", null)
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { core.siteSettings().showBookmarkFolder(initialFolder); }
                }).create();
        dialog.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface ignored) { core.siteSettings().showBookmarkFolder(initialFolder); }
        });
        Dialogs.onPositiveClick(dialog, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String normalized = core.nav().normalizeConfiguredHomeUrl(url.getText().toString());
                if (normalized.length() == 0) { url.setError("请输入有效的 HTTP(S) 网址"); return; }
                String name = title.getText().toString().trim();
                if (name.length() == 0) name = hostOf(normalized);
                if (existing == null) {
                    BrowserDataStore.Bookmark added = core.dataStore.addBookmark(name, normalized);
                    if (added == null) { url.setError("这个网址已经收藏"); return; }
                    core.bookmarkFolders.setParentForUrl(added.url, selectedFolder[0]);
                } else {
                    if (!core.dataStore.updateBookmark(existing.url, name, normalized)) {
                        url.setError("网址无效或已经存在"); return;
                    }
                    core.bookmarkFolders.updateUrl(existing.url, normalized);
                    core.bookmarkFolders.setParentForUrl(normalized, selectedFolder[0]);
                }
                dialog.dismiss();
                core.siteSettings().refreshHomeAfterLibraryChange();
                core.siteSettings().showBookmarkFolder(selectedFolder[0]);
            }
        });
        dialog.show();
    }

    void showBookmarkFolderPicker(final String[] selected, final Button label) {
        final ArrayList<BookmarkFolderStore.Folder> folders = new ArrayList<BookmarkFolderStore.Folder>(core.bookmarkFolders.allFolders());
        Collections.sort(folders, new java.util.Comparator<BookmarkFolderStore.Folder>() {
            @Override public int compare(BookmarkFolderStore.Folder a, BookmarkFolderStore.Folder b) {
                return core.bookmarkFolders.path(a.id).compareToIgnoreCase(core.bookmarkFolders.path(b.id));
            }
        });
        String[] names = new String[folders.size() + 1];
        names[0] = "全部收藏（主页快捷栏）";
        int checked = 0;
        for (int i = 0; i < folders.size(); i++) {
            names[i + 1] = core.bookmarkFolders.path(folders.get(i).id);
            if (folders.get(i).id.equals(selected[0])) checked = i + 1;
        }
        new AlertDialog.Builder(core).setTitle("选择文件夹").setSingleChoiceItems(names, checked,
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        selected[0] = which == 0 ? BookmarkFolderStore.ROOT : folders.get(which - 1).id;
                        label.setText("保存位置：" + core.bookmarkFolders.path(selected[0]));
                        dialog.dismiss();
                    }
                }).setNegativeButton("取消", null).show();
    }

    void showBookmarkFolderEditor(final BookmarkFolderStore.Folder existing, final String parentId) {
        final EditText name = new EditText(core);
        name.setHint("文件夹名称"); name.setSingleLine(true); name.setText(existing == null ? "" : existing.name);
        final CheckBox home = new CheckBox(core);
        home.setText("在主页快捷网站栏显示"); home.setChecked(existing != null && existing.showOnHome);
        LinearLayout fields = new LinearLayout(core);
        fields.setOrientation(LinearLayout.VERTICAL); fields.setPadding(dp(18), 0, dp(18), 0);
        fields.addView(name); fields.addView(home);
        final AlertDialog dialog = new AlertDialog.Builder(core).setTitle(existing == null ? "新建子文件夹" : "编辑文件夹")
                .setView(fields).setPositiveButton("保存", null)
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { core.siteSettings().showBookmarkFolder(parentId); }
                }).create();
        dialog.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface ignored) { core.siteSettings().showBookmarkFolder(parentId); }
        });
        Dialogs.onPositiveClick(dialog, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String title = name.getText().toString().trim();
                if (title.length() == 0) { name.setError("请输入文件夹名称"); return; }
                boolean saved = existing == null
                        ? core.bookmarkFolders.create(title, parentId, home.isChecked()) != null
                        : core.bookmarkFolders.update(existing.id, title, existing.parentId, home.isChecked());
                if (!saved) { name.setError("无法保存文件夹"); return; }
                dialog.dismiss(); core.siteSettings().refreshHomeAfterLibraryChange(); core.siteSettings().showBookmarkFolder(parentId);
            }
        });
        dialog.show();
    }

    void showBookmarkFolderActions(final BookmarkFolderStore.Folder folder) {
        core.chrome().showActionSheet(folder.name, core.bookmarkFolders.path(folder.id),
                new String[] { "重命名与主页显示", "删除文件夹\n子文件夹会删除，网站移回全部收藏" },
                new int[] { BrowserIconView.SETTINGS, BrowserIconView.CLOSE },
                new int[] { SHEET_ROW_NAVIGATE, SHEET_ROW_ACTION }, null,
                new Runnable() { @Override public void run() { core.siteSettings().showBookmarkFolder(folder.id); } },
                new BrowserCore.SheetHandler() {
                    @Override public void onItem(int which) {
                        if (which == 0) showBookmarkFolderEditor(folder, folder.parentId);
                        else confirmDeleteBookmarkFolder(folder, true);
                    }
                });
    }

    void confirmDeleteBookmarkFolder(final BookmarkFolderStore.Folder folder, final boolean returnToActions) {
        if (folder == null || core.bookmarkFolders.folder(folder.id) == null) {
            toast("文件夹已经不存在");
            core.siteSettings().showBookmarkFolder(folder == null ? BookmarkFolderStore.ROOT : folder.parentId);
            return;
        }
        int nested = core.bookmarkFolders.descendantFolderCount(folder.id);
        int bookmarks = core.bookmarkFolders.bookmarkCountInTree(folder.id);
        StringBuilder message = new StringBuilder("“").append(folder.name).append("”会被删除");
        if (nested > 0) message.append("，同时删除 ").append(nested).append(" 个子文件夹");
        if (bookmarks > 0) message.append("。其中 ").append(bookmarks).append(" 个网站不会删除，会移回全部收藏");
        message.append("。");
        new AlertDialog.Builder(core).setTitle("删除文件夹？").setMessage(message.toString())
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (!core.bookmarkFolders.remove(folder.id)) {
                            toast("删除失败：文件夹已经不存在");
                        } else {
                            core.siteSettings().refreshHomeAfterLibraryChange();
                            toast("文件夹已删除");
                        }
                        core.siteSettings().showBookmarkFolder(folder.parentId);
                    }
                }).setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (returnToActions) showBookmarkFolderActions(folder); else core.siteSettings().showBookmarkFolder(folder.id);
                    }
                }).setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface dialog) {
                        if (returnToActions) showBookmarkFolderActions(folder); else core.siteSettings().showBookmarkFolder(folder.id);
                    }
                }).show();
    }

    void showHistoryList(final String query) {
        if (core.dataStore == null) return;
        core.chrome().dismissOverlayForNavigation();
        final int pageBackground = core.nightMode ? DARK_BACKGROUND : WHITE;
        final int cardBackground = core.nightMode ? DARK_CARD : WHITE;
        final int pageText = core.nightMode ? DARK_TEXT : TEXT;
        final int pageMuted = core.nightMode ? DARK_MUTED : MUTED;
        final FrameLayout overlay = core.chrome().obtainOverlay(pageBackground);
        overlay.setClickable(true);
        overlay.setFocusableInTouchMode(true);

        LinearLayout page = new LinearLayout(core);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(14), dp(16), dp(14), dp(12));
        overlay.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final SheetHeader header = new SheetHeader.Builder(core)
                .title("历史记录", 20f, pageText)
                .back(true, "返回书签与历史")
                .action(BrowserIconView.DELETE, "清空历史记录")
                .close(true, "返回网页")
                .iconSize(48, pageText)
                .countColor(pageMuted)
                .titleInsets(6, 8)
                .padding(0, 2, 0, 2)
                .build(
                        new View.OnClickListener() {
                            @Override public void onClick(View view) { core.chrome().navigateOverlayBack(); }
                        },
                        new View.OnClickListener() {
                            @Override public void onClick(View view) {
                                if (core.dataStore.historyCount() == 0) { toast("历史记录已经为空"); return; }
                                confirmClearHistory(new Runnable() {
                                    @Override public void run() { showHistoryList(""); }
                                });
                            }
                        },
                        new View.OnClickListener() {
                            @Override public void onClick(View view) { core.chrome().dismissOverlay(); }
                        });
        page.addView(header.view(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)));

        LinearLayout searchPill = new LinearLayout(core);
        searchPill.setOrientation(LinearLayout.HORIZONTAL);
        searchPill.setGravity(Gravity.CENTER_VERTICAL);
        searchPill.setPadding(dp(12), 0, dp(4), 0);
        searchPill.setBackground(core.roundRect(core.nightMode ? 0xff303337 : SURFACE, 20));
        final EditText search = new EditText(core);
        search.setSingleLine(true);
        search.setText(query == null ? "" : query);
        search.setHint("搜索标题或网址");
        search.setHintTextColor(pageMuted);
        search.setTextColor(pageText);
        search.setTextSize(14.5f);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        search.setPadding(0, 0, dp(6), 0);
        searchPill.addView(search, new LinearLayout.LayoutParams(0, dp(46), 1f));
        BrowserIconView runSearch = core.chrome().iconButton(BrowserIconView.SEARCH, "搜索历史记录");
        runSearch.setTintColor(pageText);
        searchPill.addView(runSearch, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        searchParams.setMargins(dp(2), 0, dp(2), dp(12));
        page.addView(searchPill, searchParams);

        final ArrayList<Object> rows = new ArrayList<Object>();
        final BaseAdapter[] adapterHolder = new BaseAdapter[1];
        final String[] activeQuery = new String[] { query == null ? "" : query.trim() };
        final FrameLayout body = new FrameLayout(core);
        final TextView empty = new TextView(core);
        empty.setTextColor(pageMuted);
        empty.setTextSize(14f);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(24), dp(24), dp(24));

        final class HistoryRow {
            final LinearLayout root;
            final TextView primary;
            final TextView secondary;
            final BrowserIconView more;

            HistoryRow() {
                root = new LinearLayout(core);
                root.setOrientation(LinearLayout.HORIZONTAL);
                root.setGravity(Gravity.CENTER_VERTICAL);
                root.setPadding(dp(16), dp(7), dp(7), dp(7));
                root.setElevation(dp(1));
                root.setClickable(true);
                LinearLayout labels = new LinearLayout(core);
                labels.setOrientation(LinearLayout.VERTICAL);
                labels.setGravity(Gravity.CENTER_VERTICAL);
                primary = new TextView(core);
                primary.setTextColor(pageText);
                primary.setTextSize(15.5f);
                primary.setSingleLine(true);
                primary.setEllipsize(android.text.TextUtils.TruncateAt.END);
                secondary = new TextView(core);
                secondary.setTextColor(pageMuted);
                secondary.setTextSize(12.5f);
                secondary.setSingleLine(true);
                secondary.setEllipsize(android.text.TextUtils.TruncateAt.END);
                labels.addView(primary, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(27)));
                labels.addView(secondary, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(23)));
                root.addView(labels, new LinearLayout.LayoutParams(0, dp(58), 1f));
                more = core.chrome().iconButton(BrowserIconView.MENU, "历史记录操作");
                more.setTintColor(pageText);
                more.setFocusable(false);
                root.addView(more, new LinearLayout.LayoutParams(dp(46), dp(46)));
            }

            void bind(final BrowserDataStore.HistoryItem item) {
                root.setBackground(core.roundRect(cardBackground, 18));
                primary.setText(item.title);
                CharSequence relative = android.text.format.DateUtils.getRelativeTimeSpanString(
                        item.visitedAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS);
                String visits = item.visits > 1 ? " · " + item.visits + " 次访问" : "";
                secondary.setText(hostOf(item.url) + " · " + relative + visits);
                root.setContentDescription(item.title + "，" + hostOf(item.url));
                root.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View view) {
                        core.chrome().dismissOverlayForNavigation();
                        core.startup().loadInput(item.url);
                    }
                });
                more.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View view) {
                        showHistoryItemActions(item, activeQuery[0]);
                    }
                });
            }
        }

        final BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return rows.size(); }
            @Override public Object getItem(int position) { return rows.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public int getViewTypeCount() { return 2; }
            @Override public int getItemViewType(int position) { return rows.get(position) instanceof String ? 0 : 1; }
            @Override public boolean isEnabled(int position) { return !(rows.get(position) instanceof String); }
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                Object value = rows.get(position);
                if (value instanceof String) {
                    TextView section = convertView instanceof TextView ? (TextView) convertView : new TextView(core);
                    section.setText((String) value);
                    section.setTextColor(BLUE);
                    section.setTextSize(13f);
                    section.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    section.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                    section.setPadding(dp(16), dp(10), dp(8), dp(8));
                    return section;
                }
                HistoryRow row;
                if (convertView == null || !(convertView.getTag() instanceof HistoryRow)) {
                    row = new HistoryRow();
                    row.root.setTag(row);
                    convertView = row.root;
                } else row = (HistoryRow) convertView.getTag();
                row.bind((BrowserDataStore.HistoryItem) value);
                return convertView;
            }
        };
        adapterHolder[0] = adapter;
        ListView list = new ListView(core);
        list.setAdapter(adapter);
        list.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        list.setDivider(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        list.setDividerHeight(dp(9));
        list.setPadding(0, 0, 0, dp(20));
        list.setClipToPadding(false);
        list.setVerticalScrollBarEnabled(false);
        body.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        body.addView(empty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Runnable rebuild = new Runnable() {
            @Override public void run() {
                rows.clear();
                List<BrowserDataStore.HistoryItem> items = core.dataStore.recentHistory(200, activeQuery[0]);
                java.util.Calendar today = java.util.Calendar.getInstance();
                today.set(java.util.Calendar.HOUR_OF_DAY, 0);
                today.set(java.util.Calendar.MINUTE, 0);
                today.set(java.util.Calendar.SECOND, 0);
                today.set(java.util.Calendar.MILLISECOND, 0);
                long todayStart = today.getTimeInMillis();
                today.add(java.util.Calendar.DAY_OF_YEAR, -1);
                long yesterdayStart = today.getTimeInMillis();
                String lastSection = "";
                for (BrowserDataStore.HistoryItem item : items) {
                    String section;
                    if (item.visitedAt >= todayStart) section = "今天";
                    else if (item.visitedAt >= yesterdayStart) section = "昨天";
                    else section = android.text.format.DateFormat.getMediumDateFormat(core)
                            .format(new java.util.Date(item.visitedAt));
                    if (!section.equals(lastSection)) {
                        rows.add(section);
                        lastSection = section;
                    }
                    rows.add(item);
                }
                boolean noResults = items.size() == 0;
                empty.setText(activeQuery[0].length() == 0 ?
                        "还没有浏览历史\n访问过的网页会按日期显示在这里" : "没有匹配的历史记录");
                empty.setVisibility(noResults ? View.VISIBLE : View.GONE);
                String heading = activeQuery[0].length() == 0 ? "历史记录" : "搜索结果";
                String count = activeQuery[0].length() == 0 ?
                        String.valueOf(core.dataStore.historyCount()) : String.valueOf(items.size());
                header.setHeading(heading, count);
                if (adapterHolder[0] != null) adapterHolder[0].notifyDataSetChanged();
            }
        };
        rebuild.run();

        View.OnClickListener searchAction = new View.OnClickListener() {
            @Override public void onClick(View view) {
                activeQuery[0] = search.getText().toString().trim();
                rebuild.run();
                core.inputCoordinator().hideKeyboard();
                search.clearFocus();
            }
        };
        runSearch.setOnClickListener(searchAction);
        search.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView view, int actionId, KeyEvent event) {
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                        (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    activeQuery[0] = search.getText().toString().trim();
                    rebuild.run();
                    core.inputCoordinator().hideKeyboard();
                    search.clearFocus();
                    return true;
                }
                return false;
            }
        });
        core.setOverlayState(page, false, new Runnable() {
            @Override public void run() { showBrowserLibrary(); }
        }, null);
        Motion.showPage(overlay, page, core.reduceMotion(), !core.overlayScrimReused);
    }

    void showHistoryItemActions(final BrowserDataStore.HistoryItem item, final String query) {
        String relative = android.text.format.DateUtils.getRelativeTimeSpanString(item.visitedAt,
                System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS).toString();
        core.chrome().showActionSheet(item.title, hostOf(item.url) + " · " + relative,
                new String[] { "打开网页", "在新标签页打开", "复制网址", "删除这条记录" },
                new int[] { BrowserIconView.SEARCH, BrowserIconView.PLUS,
                        BrowserIconView.SHARE, BrowserIconView.DELETE },
                new int[] { SHEET_ROW_ACTION, SHEET_ROW_ACTION, SHEET_ROW_ACTION, SHEET_ROW_ACTION },
                null, new Runnable() {
                    @Override public void run() { showHistoryList(query); }
                }, new BrowserCore.SheetHandler() {
                    @Override public void onItem(int which) {
                        if (which == 0) core.startup().loadInput(item.url);
                        else if (which == 1) core.tabs().openUrlInNewTab(item.url, true);
                        else if (which == 2) {
                            ClipboardManager manager = (ClipboardManager) core.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (manager != null) manager.setPrimaryClip(ClipData.newPlainText("历史记录网址", item.url));
                            toast("网址已复制");
                            showHistoryList(query);
                        } else {
                            core.dataStore.removeHistory(item.url);
                            toast("这条历史记录已删除");
                            showHistoryList(query);
                        }
                    }
                });
    }

    void confirmClearHistory() { confirmClearHistory(null); }

    void confirmClearHistory(final Runnable returnAction) {
        final DialogInterface.OnClickListener back = new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface dialog, int which) { core.continueSettingsPanel(returnAction); }
        };
        final DialogInterface.OnCancelListener cancel = new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface dialog) { core.continueSettingsPanel(returnAction); }
        };
        new AlertDialog.Builder(core).setTitle("清空历史记录？").setMessage("书签、密码和网站登录状态不会删除。")
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        core.dataStore.clearHistory();
                        core.webView.clearHistory();
                        core.connectionHints.clearConnectionHints();
                        toast("历史记录已清空");
                        core.continueSettingsPanel(returnAction);
                    }
                }).setNegativeButton("取消", back).setOnCancelListener(cancel).show();
    }

    int importBookmarkHtml(String raw) {
        List<BookmarkHtmlParser.Item> items = BookmarkHtmlParser.parse(raw);
        if (items.isEmpty()) throw new IllegalArgumentException("HTML 中没有可导入的网页书签");
        HashMap<String, String> folderIds = new HashMap<String, String>();
        int imported = 0;
        for (BookmarkHtmlParser.Item item : items) {
            BrowserDataStore.Bookmark added = core.dataStore.addBookmark(item.title, item.url);
            if (added == null) continue;
            imported++;
            String parent = BookmarkFolderStore.ROOT;
            StringBuilder path = new StringBuilder();
            for (String name : item.folders) {
                if (path.length() > 0) path.append('/');
                path.append(name);
                String key = path.toString();
                String folderId = folderIds.get(key);
                if (folderId == null) {
                    BookmarkFolderStore.Folder found = null;
                    for (BookmarkFolderStore.Folder candidate : core.bookmarkFolders.foldersIn(parent))
                        if (candidate.name.equals(name)) { found = candidate; break; }
                    if (found == null) found = core.bookmarkFolders.create(name, parent, false);
                    if (found == null) break;
                    folderId = found.id;
                    folderIds.put(key, folderId);
                }
                parent = folderId;
            }
            core.bookmarkFolders.setParentForUrl(added.url, parent);
        }
        if (imported == 0) throw new IllegalArgumentException("没有新的网页书签可导入");
        return imported;
    }
}

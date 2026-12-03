import type { ThemeConfig } from "antd";

/**
 * Octopus 设计令牌（唯一来源）。
 * - TSX 中的颜色一律引用 palette，不再写死十六进制；
 * - CSS 中使用 styles/tokens.css 的 --oct-* 变量（值与这里保持一致，tests/theme-tokens.test.mjs 会校验）；
 * - Ant Design 组件通过 antdTheme 获得同一套主色与语义色。
 */
export const palette = {
  primary: "#4f62c0",
  primaryLight: "#8492d6",
  primaryBorder: "#c1c9ec",
  primaryBg: "#edf0fb",
  success: "#2b8a69",
  successText: "#237357",
  successBorder: "#b9dfd0",
  successBg: "#edf7f2",
  successLight: "#8bc8b1",
  warning: "#c28a27",
  warningBg: "#fff7e8",
  orange: "#c77b39",
  volcano: "#d16c4e",
  error: "#ce5a62",
  errorText: "#ad424c",
  errorBorder: "#efc9cd",
  errorBg: "#fcf0f1",
  purple: "#8266bd",
  purpleBg: "#f3effa",
  cyan: "#318c9b",
  cyanBg: "#edf6f8",
  text: "#25324a",
  textSecondary: "#607089",
  textTertiary: "#7c899c",
  textQuaternary: "#bac3d0",
  border: "#dce2ec",
  borderSubtle: "#e9edf3",
  bgSubtle: "#f5f7fb",
  bgHover: "#eef2f8",
  bgContainer: "#ffffff",
  textOnDark: "#ffffff",
  codeBg: "#202838",
  codeText: "#dce4f0",
  diffAddedBg: "#e6ffec",
  diffAddedText: "#1a7f37",
  diffRemovedBg: "#ffebe9",
  diffRemovedText: "#cf222e",
} as const;

export type PaletteKey = keyof typeof palette;

/** 分析任务 / 审查结果等状态的统一配色。 */
export const statusColor: Record<string, string> = {
  COMPLETED: palette.success,
  PASS: palette.success,
  RUNNING: palette.primary,
  QUEUED: palette.primary,
  FAILED: palette.error,
  FAIL: palette.error,
  PENDING: palette.border,
  SKIPPED: palette.warning,
  DEGRADED: palette.orange,
  INCONCLUSIVE: palette.warning,
};

/** Code Review 问题严重度配色（审查页与审查历史共用）。 */
export const severityColor: Record<string, string> = {
  BLOCKER: palette.error,
  CRITICAL: palette.volcano,
  WARNING: palette.warning,
  INFO: palette.primary,
};

export const antdTheme: ThemeConfig = {
  token: {
    colorPrimary: palette.primary,
    colorSuccess: palette.success,
    colorWarning: palette.warning,
    colorError: palette.error,
    colorInfo: palette.primary,
    colorTextBase: palette.text,
    colorTextSecondary: palette.textSecondary,
    colorBgLayout: palette.bgSubtle,
    colorBorder: palette.border,
    colorBorderSecondary: palette.borderSubtle,
    controlHeight: 36,
    borderRadius: 8,
    fontFamily: "var(--sans)",
  },
  components: {
    Layout: { headerBg: palette.bgContainer, siderBg: palette.bgContainer },
    Card: { borderRadiusLG: 12, headerFontSize: 15 },
    Button: { primaryShadow: "none", defaultShadow: "none", fontWeight: 500 },
    Menu: { itemHeight: 40, itemBorderRadius: 8, itemColor: palette.textSecondary,
      itemSelectedBg: palette.primaryBg, itemSelectedColor: palette.primary,
      itemHoverBg: palette.bgSubtle, subMenuItemBg: palette.bgContainer },
    Table: { headerBg: palette.bgSubtle, headerColor: palette.textSecondary,
      rowHoverBg: palette.bgSubtle, headerSplitColor: "transparent" },
    Tabs: { titleFontSize: 13 },
  },
};

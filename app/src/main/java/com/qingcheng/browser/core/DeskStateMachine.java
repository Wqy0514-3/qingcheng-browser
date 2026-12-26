package com.qingcheng.browser.core;

/**
 * 电脑模式（DeskMouse）触摸手势状态机（v1.3.0 阶段 3）。
 *
 * 为什么要有显式状态机：以前各种 boolean（moved / webStreaming / selecting / twoGesture /
 * twoMode）互相组合，存在 2^n 种组合，排查「为什么这次松手没点击 / 滚着滚着变缩放」只能靠猜。
 * 现在把主状态收敛成一个枚举，任何时刻只可能处于其中一种：
 *
 *   IDLE         没有手指按下
 *   PRESSED      单指按下、位移还没超过点击容差（复制模式长按 480ms → 开始选字；
 *                双击的第二下按住 220ms → 开始按住左键拖元素）
 *   DRAG_CURSOR  单指拖动光标（不选字 / 不拖元素）
 *   DRAG_ELEMENT 双击按住：鼠标左键按下并拖动光标下的元素（滑块、滚动条等，v1.3.2）
 *   SELECTING    复制模式下按住拖动选字
 *   TWO_PENDING  第二根手指落下，还没判定是「双指滑动」还是「双指捏合」
 *   TWO_SCROLL   双指滚动光标所在区域
 *   TWO_PINCH    双指捏合 / 整段触摸已转交 WebView 缩放
 *
 * v1.3.2：右键菜单整体删除（不再有「长按 / 双指点击 = 右键」），新增 DRAG_ELEMENT。
 *
 * 转移规则集中在这里，纯 Java 无 Android 依赖，可直接跑自动化测试。
 */
public final class DeskStateMachine {

    public enum State {
        IDLE,
        PRESSED,
        DRAG_CURSOR,
        DRAG_ELEMENT,
        SELECTING,
        TWO_PENDING,
        TWO_SCROLL,
        TWO_PINCH
    }

    public enum Event {
        /** 第一根手指按下 */
        DOWN,
        /** 单指位移超过点击容差（普通模式 → 拖光标） */
        MOVE_SLOP,
        /** 双击的第二下开始按住左键拖元素（按住超时 / 按下即拖） */
        MOVE_DRAG,
        /** 复制模式：带着已放好的起点拖动 / 长按进入选字 */
        MOVE_SELECT,
        /** 第二根手指落下 */
        POINTER_DOWN,
        /** 判定为双指滚动 */
        TWO_SCROLL,
        /** 判定为双指捏合（整段转交 WebView） */
        TWO_PINCH,
        /** 双指中抬起一根手指（仍在本次手势内） */
        POINTER_UP,
        /** 最后一根手指抬起 */
        UP,
        /** 手势被系统取消 */
        CANCEL,
        /** 外部强制复位（切模式 / 切页面 / 销毁） */
        RESET
    }

    private DeskStateMachine() {
    }

    /**
     * 计算下一个状态。规则：
     *   - DOWN 永远进入 PRESSED（清掉上一次手势的任何残留）；
     *   - RESET / UP / CANCEL 永远回到 IDLE；
     *   - 其余事件只在当前状态允许时生效，不允许时保持原状态（不抛异常，保证线上稳妥）。
     */
    public static State next(State current, Event event) {
        if (event == null) {
            return current == null ? State.IDLE : current;
        }
        if (current == null) {
            current = State.IDLE;
        }
        switch (event) {
            case DOWN:
                return State.PRESSED;
            case RESET:
            case UP:
            case CANCEL:
                return State.IDLE;
            default:
                break;
        }
        switch (current) {
            case IDLE:
                return State.IDLE;
            case PRESSED:
                if (event == Event.MOVE_SLOP) {
                    return State.DRAG_CURSOR;
                }
                if (event == Event.MOVE_SELECT) {
                    return State.SELECTING;
                }
                if (event == Event.MOVE_DRAG) {
                    return State.DRAG_ELEMENT;
                }
                if (event == Event.POINTER_DOWN) {
                    return State.TWO_PENDING;
                }
                return State.PRESSED;
            case DRAG_CURSOR:
                if (event == Event.POINTER_DOWN) {
                    return State.TWO_PENDING;
                }
                return State.DRAG_CURSOR;
            case DRAG_ELEMENT:
                if (event == Event.POINTER_DOWN) {
                    return State.TWO_PENDING;
                }
                if (event == Event.MOVE_DRAG) {
                    return State.DRAG_ELEMENT;
                }
                return State.DRAG_ELEMENT;
            case SELECTING:
                if (event == Event.POINTER_DOWN) {
                    return State.TWO_PENDING;
                }
                if (event == Event.MOVE_SELECT) {
                    return State.SELECTING;
                }
                return State.SELECTING;
            case TWO_PENDING:
                if (event == Event.TWO_SCROLL) {
                    return State.TWO_SCROLL;
                }
                if (event == Event.TWO_PINCH) {
                    return State.TWO_PINCH;
                }
                if (event == Event.POINTER_UP) {
                    return State.TWO_PENDING;
                }
                return State.TWO_PENDING;
            case TWO_SCROLL:
                return State.TWO_SCROLL;
            case TWO_PINCH:
                return State.TWO_PINCH;
            default:
                return State.IDLE;
        }
    }

    /** 当前是否处于「本次手势出现过双指」的阶段（双指点击 / 滚动 / 捏合都算） */
    public static boolean isTwoGesture(State s) {
        return s == State.TWO_PENDING || s == State.TWO_SCROLL || s == State.TWO_PINCH;
    }

    public static boolean isSelecting(State s) {
        return s == State.SELECTING;
    }

    /** v1.3.2：是否正在「按住左键拖元素」 */
    public static boolean isDraggingElement(State s) {
        return s == State.DRAG_ELEMENT;
    }

    public static boolean isStreaming(State s) {
        return s == State.TWO_PINCH;
    }
}
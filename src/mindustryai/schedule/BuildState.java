package mindustryai.schedule;

/**
 * 工单 05：建造组件三态返回契约（纯 Java，无游戏依赖）。
 *
 * - {@link #QUEUED}：本组件本轮排上了新计划，结束本轮管线遍历；
 * - {@link #BUSY}：本组件的焦点批次仍在施工，不再开新批次并结束本轮遍历；
 * - {@link #IDLE}：本组件当前无需求、缺前置、买不起或本轮无成果，让位给后续组件。
 */
public enum BuildState {
    QUEUED,
    BUSY,
    IDLE
}

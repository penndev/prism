<template>
  <div class="panel" :style="{ height: panelHeightPx }">
    <div
      class="panel-resize-handle"
      :title="t('log.dragToResize')"
      @mousedown="startResize($event)"
    />
    <div class="panel-header">
      <span>{{ t(`log.${kind}Title`) }}</span>
      <div class="panel-actions">
        <a-button type="text" size="small" @click="clearLogs">
          {{ t("log.clear") }}
        </a-button>
        <a-button type="text" size="small" @click="onClose">
          <CloseOutlined />
        </a-button>
      </div>
    </div>
    <div ref="contentEl" class="panel-content" @scroll="onScroll">
      <div v-for="line in lines" :key="line.id">{{ line.text }}</div>
      <template v-if="lines.length === 0">{{ t(`log.${kind}Empty`) }}</template>
    </div>
  </div>
</template>

<script setup>
import { ref, nextTick, onMounted, onBeforeUnmount } from "vue";
import { Events } from "@wailsio/runtime";
import { CloseOutlined } from "@ant-design/icons-vue";
import { t } from "@/locale";
import { theme } from "ant-design-vue";
import { AppConfig } from "@bindings/desktop/internal/appconst";
import { formatLogLine } from "@/utils";

const { token } = theme.useToken();

const MAX_LOG_LINES = 1000;

const props = defineProps({
  panelHeightPx: String,
  onClose: Function,
  startResize: Function,
  /** status / connection / dns */
  kind: { type: String, required: true },
});

const lines = ref([]);
let lineSeq = 0;

// 贴在底部时跟随新日志。滚离底部，或面板里有选中文字时，停在原地。
const contentEl = ref(null);
let stick = true;

function onScroll() {
  const node = contentEl.value;
  stick = node.scrollHeight - node.scrollTop - node.clientHeight < 8;
}

function follow() {
  if (!stick) return;
  nextTick(() => {
    const node = contentEl.value;
    if (!node || !stick) return;
    const sel = window.getSelection();
    if (sel && !sel.isCollapsed && node.contains(sel.anchorNode)) return;
    node.scrollTop = node.scrollHeight;
  });
}

function clearLogs() {
  lines.value = [];
  stick = true;
}

let eventOff = null;
onMounted(async () => {
  try {
    const appConst = await AppConfig();
    const eventName = {
      status: appConst.LogTypeName_STATUS,
      connection: appConst.LogTypeName_LOG,
      dns: appConst.LogTypeName_DNS,
    }[props.kind];
    // 整个 BottomBar 挂在 enableLogRecording 的 v-if 下，这里不用再判一次
    eventOff = Events.On(eventName, (eventPayload) => {
      const line = formatLogLine(eventPayload.data);
      if (!line) return;
      lines.value.push({ id: ++lineSeq, text: line });
      if (lines.value.length > MAX_LOG_LINES) {
        lines.value.shift();
      }
      follow();
    });
  } catch (e) {
    console.error("[LogPanel] AppConfig() failed:", e);
  }
});

onBeforeUnmount(() => {
  eventOff?.();
});
</script>

<style scoped lang="scss">
.panel {
  display: flex;
  flex-direction: column;
  min-height: 0;
  padding-top: 6px;
  border-top: 1px solid v-bind("token.colorBorderSecondary");
  background: v-bind("token.colorBgContainer");
  position: relative;
  box-sizing: border-box;

  .panel-resize-handle {
    position: absolute;
    left: 0;
    right: 0;
    top: 0;
    height: 4px;
    cursor: ns-resize;
    z-index: 1;
    background: transparent;
    transition: background 0.15s;
    &:hover {
      background: rgba(66, 133, 244, 0.2);
    }
  }

  .panel-header {
    flex-shrink: 0;
    height: 32px;
    padding: 0 10px;
    display: flex;
    align-items: center;
    justify-content: space-between;

    .panel-actions {
      display: flex;
      align-items: center;
      gap: 4px;
    }
    font-size: 12px;
    font-weight: 500;
    color: v-bind("token.colorText");
    border-bottom: 1px solid v-bind("token.colorBorderSecondary");
    background: v-bind("token.colorBgContainer");
  }

  .panel-content {
    flex: 1;
    min-height: 0;
    margin: 0;
    padding: 8px 10px;
    overflow: auto;
    font-family:
      ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, "Liberation Mono",
      "Courier New", monospace;
    font-size: 12px;
    line-height: 1.5;
    white-space: pre;
    word-break: normal;
    color: v-bind("token.colorText");
    background: v-bind("token.colorFillAlter");
    user-select: text;
  }
}
</style>

<template>
  <div class="proxy-panel">
    <div class="panel-head">
      <span>{{ t("proxy.title") }}</span>
      <button
        type="button"
        class="head-btn"
        :title="t('settings.ruleTitle')"
        :disabled="!settingsStore.webBaseURL"
        @click="openRuleEditor"
      >
        <svg class="head-icon" viewBox="0 0 24 24" aria-hidden="true">
          <path
            fill="currentColor"
            d="M19.14,12.94c0.04-0.3,0.06-0.61,0.06-0.94c0-0.32-0.02-0.64-0.07-0.94l2.03-1.58c0.18-0.14,0.23-0.41,0.12-0.61l-1.92-3.32c-0.12-0.22-0.37-0.29-0.59-0.22l-2.39,0.96c-0.5-0.38-1.03-0.7-1.62-0.94L14.4,2.81c-0.04-0.24-0.24-0.41-0.48-0.41h-3.84c-0.24,0-0.43,0.17-0.47,0.41L9.25,5.35C8.66,5.59,8.12,5.92,7.63,6.29L5.24,5.33c-0.22-0.08-0.47,0-0.59,0.22L2.74,8.87C2.62,9.08,2.66,9.34,2.86,9.48l2.03,1.58C4.84,11.36,4.8,11.69,4.8,12s0.02,0.64,0.07,0.94l-2.03,1.58c-0.18,0.14-0.23,0.41-0.12,0.61l1.92,3.32c0.12,0.22,0.37,0.29,0.59,0.22l2.39-0.96c0.5,0.38,1.03,0.7,1.62,0.94l0.36,2.54c0.05,0.24,0.24,0.41,0.48,0.41h3.84c0.24,0,0.44-0.17,0.47-0.41l0.36-2.54c0.59-0.24,1.13-0.56,1.62-0.94l2.39,0.96c0.22,0.08,0.47,0,0.59-0.22l1.92-3.32c0.12-0.22,0.07-0.47-0.12-0.61L19.14,12.94z M12,15.6c-1.98,0-3.6-1.62-3.6-3.6s1.62-3.6,3.6-3.6s3.6,1.62,3.6,3.6S13.98,15.6,12,15.6z"
          />
        </svg>
      </button>
    </div>
    <div class="proxy-row">
      <div class="proxy-main">
        <div v-if="serverStore.selectedServer" class="proxy-name">
          {{
            serverStore.selectedServer.remark || serverStore.selectedServer.host
          }}
        </div>
        <div v-else class="proxy-name is-empty">{{ t("proxy.selectTip") }}</div>
        <div v-if="serverStore.selectedServer" class="proxy-meta">
          <span class="proxy-state" :class="{ on: running }">
            {{ running ? t("proxy.started") : t("proxy.stopped") }}
          </span>
          <button
            type="button"
            class="proxy-remove"
            @click="serverStore.selectedServer = null"
          >
            {{ t("proxy.removeButton") }}
          </button>
        </div>
      </div>
      <a-switch
        v-model:checked="running"
        :loading="switching"
        :disabled="!serverStore.selectedServer"
      />
    </div>
  </div>
</template>

<script setup>
import { ref, watch } from "vue";
import { theme, message } from "ant-design-vue";
import { useServerStore } from "../stores/server";
import { useSettingsStore } from "@/stores/settings";
import { t } from "@/locale";
import { extendServerItem, debounce } from "@/utils";

import { Storage } from "@bindings/desktop/internal/storage";
import {
  SetStart,
  SetRemote,
  SetRunning,
} from "@bindings/desktop/internal/proxy/proxy";
import { OpenExternalURL } from "@bindings/desktop/internal/appconst";

const { token } = theme.useToken();
const settingsStore = useSettingsStore();
const serverStore = useServerStore();

const running = ref(false);
const switching = ref(false);

/** 在浏览器中打开规则编辑器 */
async function openRuleEditor() {
  try {
    await OpenExternalURL(`${settingsStore.webBaseURL}/rule/`);
  } catch (e) {
    message.error(e?.message || t("settings.openBrowserFailed"));
  }
}

/** 开关变化时启动或关闭，并记下状态 */
watch(running, async (on, prev) => {
  switching.value = true;
  try {
    await SetRunning(on);
    settingsStore.running = on;
  } catch (e) {
    running.value = prev;
    message.error(e?.message ?? "");
  } finally {
    switching.value = false;
  }
});

/** 选中/取消服务器时：持久化选择并设置/停止远程代理 */
async function applySelectedServer(server) {
  try {
    if (server?.host && server?.protocol) {
      await Storage.SetSelectedServer(server);
      await SetRemote(extendServerItem(server)._id);
    } else {
      // 本地监听要一直开着给 web 管理页用，只卸掉远程节点。
      await Storage.ClearSelectedServer();
      await SetRemote("");
      running.value = false;
    }
  } catch (e) {
    message.error(e?.message || t("serverList.operationFailed"));
  }
}
watch(() => serverStore.selectedServer, applySelectedServer);

/** 本地代理监听地址变更时重启 SetStart */
async function startLocalProxy() {
  const { host, port, username, password } = settingsStore.proxy;
  try {
    await SetStart(`${host}:${port}`, username, password);
  } catch (e) {
    message.error(e?.message || t("serverList.operationFailed"));
  }
}
watch(() => settingsStore.proxy, debounce(startLocalProxy, 1000), {
  deep: true,
});

// 先开本地监听和节点，再按上次的开关启动。没节点时不能启动。
(async () => {
  await startLocalProxy();
  await applySelectedServer(serverStore.selectedServer);
  if (serverStore.selectedServer?.host && settingsStore.running) {
    running.value = true;
  }
})();
</script>

<style lang="scss" scoped>
.proxy-panel {
  flex-shrink: 0;
  overflow: hidden;
  border: 1px solid v-bind("token.colorBorderSecondary");
  border-radius: 10px;
  background: v-bind("token.colorBgContainer");

  .panel-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    min-height: 40px;
    padding: 0 8px 0 14px;
    border-bottom: 1px solid v-bind("token.colorBorderSecondary");
    font-size: 14px;
    font-weight: 600;
  }

  .head-btn {
    width: 28px;
    height: 28px;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    padding: 0;
    border: 0;
    border-radius: 6px;
    background: none;
    color: v-bind("token.colorTextSecondary");
    font-size: 15px;
    cursor: pointer;

    &:hover:not(:disabled) {
      background: v-bind("token.colorFillAlter");
      color: v-bind("token.colorText");
    }

    &:disabled {
      color: v-bind("token.colorTextDisabled");
      cursor: not-allowed;
    }

    .head-icon {
      width: 18px;
      height: 18px;
    }
  }

  .proxy-row {
    display: flex;
    align-items: center;
    gap: 12px;
    min-height: 44px;
    padding: 12px 16px;
  }

  .proxy-main {
    flex: 1;
    min-width: 0;
  }

  .proxy-name {
    overflow: hidden;
    font-size: 15px;
    font-weight: 600;
    line-height: 1.3;
    color: v-bind("token.colorText");
    text-overflow: ellipsis;
    white-space: nowrap;

    &.is-empty {
      font-size: 13px;
      font-weight: 400;
      color: v-bind("token.colorTextSecondary");
    }
  }

  .proxy-meta {
    display: flex;
    align-items: center;
    gap: 10px;
    margin-top: 2px;
  }

  .proxy-state {
    font-size: 12px;
    line-height: 1;
    color: v-bind("token.colorTextSecondary");

    &.on {
      color: v-bind("token.colorPrimary");
    }
  }

  .proxy-remove {
    padding: 0;
    border: 0;
    background: none;
    font-size: 12px;
    line-height: 1;
    color: v-bind("token.colorTextSecondary");
    cursor: pointer;

    &:hover {
      color: v-bind("token.colorError");
    }
  }
}
</style>

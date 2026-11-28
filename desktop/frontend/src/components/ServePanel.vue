<template>
  <div class="server-panel">
    <div class="panel-head">
      <span>{{ t("serverList.title") }}</span>
      <span class="panel-head-actions">
        <button
          type="button"
          :title="t('serverList.addButton')"
          @click="edit.open()"
        >
          <PlusOutlined />
        </button>
        <button
          type="button"
          :title="t('serverList.addSubscribe')"
          @click="openSubscribe()"
        >
          <!-- antd 没有 RSS 图标，按 Outlined 的细线风格画 -->
          <svg
            class="head-icon"
            viewBox="0.9 0.9 22.2 22.2"
            fill="none"
            stroke="currentColor"
            stroke-width="1.7"
            stroke-linecap="round"
            aria-hidden="true"
          >
            <circle cx="5" cy="19" r="1.4" fill="currentColor" stroke="none" />
            <path d="M4 11a9 9 0 0 1 9 9" />
            <path d="M4 4a16 16 0 0 1 16 16" />
          </svg>
        </button>
        <button
          type="button"
          :title="t('serverList.pingAll')"
          :disabled="servers.length === 0 || pingingAll"
          @click="pingAllServers"
        >
          <svg
            class="head-icon"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="1.7"
            stroke-linecap="round"
            aria-hidden="true"
          >
            <path
              d="M4 20.6v-4.2M9.33 20.6v-7.8M14.67 20.6v-11.6M20 20.6V3.4"
            />
          </svg>
        </button>
      </span>
    </div>
    <div class="list" v-if="servers.length > 0 || subscriptions.length > 0">
      <div v-if="groups.has('')" class="group">
        <node-row
          v-for="item in groups.get('')"
          :key="item._id"
          :item="item"
          :active="item._id === selectedId"
          @pick="serverStore.selectedServer = stripForStorage(item)"
          @menu="(key) => onRowMenu(item, key)"
        />
      </div>

      <div v-for="s in subscriptions" :key="s.id" class="group">
        <div
          class="sub-head"
          @click="
            collapsed.has(s.id) ? collapsed.delete(s.id) : collapsed.add(s.id)
          "
        >
          <RightOutlined v-if="collapsed.has(s.id)" class="chevron" />
          <DownOutlined v-else class="chevron" />
          <div class="sub-main">
            <div class="sub-title">{{ s.remark || s.type }}</div>
            <div class="sub-url">{{ s.url }}</div>
          </div>
          <LoadingOutlined v-if="refreshingId === s.id" class="sub-count" />
          <span v-else class="sub-count">{{
            groups.get(s.id)?.length ?? 0
          }}</span>
          <a-dropdown :trigger="['click']">
            <button type="button" class="more" @click.stop>
              <MoreOutlined />
            </button>
            <template #overlay>
              <a-menu @click="({ key }) => onSubMenu(s, key)">
                <a-menu-item key="refresh" :disabled="refreshingId !== ''">
                  {{ t("serverList.subscribeRefresh") }}
                </a-menu-item>
                <a-menu-item key="edit">{{
                  t("serverList.subscribeEdit")
                }}</a-menu-item>
                <a-menu-item key="delete" danger>
                  {{ t("serverList.subscribeDelete") }}
                </a-menu-item>
              </a-menu>
            </template>
          </a-dropdown>
        </div>
        <template v-if="!collapsed.has(s.id)">
          <node-row
            v-for="item in groups.get(s.id)"
            :key="item._id"
            :item="item"
            :active="item._id === selectedId"
            @pick="serverStore.selectedServer = stripForStorage(item)"
            @menu="(key) => onRowMenu(item, key)"
          />
        </template>
      </div>
    </div>

    <div class="empty" v-else>
      <a-empty :description="t('serverList.emptyDescription')" />
    </div>

    <a-modal
      v-model:open="edit.visible"
      :title="
        edit.editingId ? t('serverList.editTitle') : t('serverList.addTitle')
      "
      :confirm-loading="edit.loading"
      @ok="edit.submit"
    >
      <a-form
        ref="editRef"
        :model="edit.form"
        :rules="edit.rules"
        layout="vertical"
      >
        <a-form-item :label="t('serverList.hostLabel')" name="host">
          <a-input
            v-model:value="edit.form.host"
            :placeholder="t('serverList.hostPlaceholder')"
            allow-clear
          />
        </a-form-item>

        <a-form-item :label="t('serverList.remarkLabel')" name="remark">
          <a-input
            v-model:value="edit.form.remark"
            :placeholder="t('serverList.remarkPlaceholder')"
            allow-clear
          />
        </a-form-item>

        <a-form-item :label="t('serverList.protocolLabel')" name="protocol">
          <a-select
            v-model:value="edit.form.protocol"
            :placeholder="t('serverList.selectProtocol')"
          >
            <a-select-option
              v-for="scheme in proxySchemes"
              :key="scheme"
              :value="scheme"
              >{{ scheme }}</a-select-option
            >
          </a-select>
        </a-form-item>

        <a-form-item :label="t('serverList.usernameLabel')" name="username">
          <a-input
            v-model:value="edit.form.username"
            :placeholder="t('serverList.usernamePlaceholder')"
            allow-clear
          />
        </a-form-item>

        <a-form-item :label="t('serverList.passwordLabel')" name="password">
          <a-input-password
            v-model:value="edit.form.password"
            :placeholder="t('serverList.passwordPlaceholder')"
            allow-clear
          />
        </a-form-item>
      </a-form>
    </a-modal>

    <a-modal
      v-model:open="sub.visible"
      :title="
        sub.editingId
          ? t('serverList.subscribeEdit')
          : t('serverList.addSubscribe')
      "
      :confirm-loading="sub.loading"
      :ok-text="t('serverList.subscribeSave')"
      @ok="submitSubscribe"
    >
      <a-form layout="vertical">
        <a-form-item :label="t('serverList.subscribeType')">
          <a-select v-model:value="sub.type">
            <a-select-option value="Prism">Prism</a-select-option>
            <a-select-option value="Shadowrocket">Shadowrocket</a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item :label="t('serverList.subscribeURL')">
          <a-input
            v-model:value="sub.url"
            :placeholder="t('serverList.subscribeURLPlaceholder')"
            allow-clear
          />
        </a-form-item>
        <a-form-item :label="t('serverList.remarkLabel')">
          <a-input
            v-model:value="sub.remark"
            :placeholder="t('serverList.remarkPlaceholder')"
            allow-clear
          />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup>
import { computed, ref, reactive, onMounted } from "vue";
import {
  DownOutlined,
  LoadingOutlined,
  MoreOutlined,
  PlusOutlined,
  RightOutlined,
} from "@ant-design/icons-vue";
import NodeRow from "./NodeRow.vue";
import { theme, Modal, message } from "ant-design-vue";
import { Storage } from "@bindings/desktop/internal/storage";
import { ProxyScheme } from "@bindings/desktop/internal/appconst";
import { TestServer } from "@bindings/desktop/internal/proxy/proxyping";
import { ConvertSubscription } from "@bindings/desktop/internal/proxy/proxy";
import { useServerStore } from "@/stores/server";
import { useSettingsStore } from "@/stores/settings";
import { t } from "@/locale";
import { extendServerItem, stripForStorage } from "@/utils";

const { token } = theme.useToken();

const serverStore = useServerStore();
const settingsStore = useSettingsStore();

const servers = ref([]);
const subscriptions = ref([]);
const pingingAll = ref(false);
const refreshingId = ref("");
const collapsed = reactive(new Set());
const editRef = ref();
const proxySchemes = ref([]);
// 按订阅 ID 分组，手动添加的节点在 "" 组。
const groups = computed(() =>
  Map.groupBy(servers.value, (s) => s.subscriptionId || ""),
);
const selectedId = computed(() =>
  serverStore.selectedServer
    ? extendServerItem(serverStore.selectedServer)._id
    : "",
);

/** 整体替换节点列表并写入存储；写入失败时还原，否则界面已经改了而存储里还是旧的 */
async function saveServers(next) {
  const backup = servers.value;
  servers.value = next.map(extendServerItem);
  try {
    await Storage.SetServers(servers.value.map(stripForStorage));
  } catch (e) {
    servers.value = backup;
    throw e;
  }
}

/** 删除节点后调用：选中的节点不在列表里了就取消选中 */
function dropMissingSelection() {
  if (
    selectedId.value &&
    !servers.value.some((s) => s._id === selectedId.value)
  ) {
    serverStore.selectedServer = null;
  }
}

/** 测速并按 _id 回写延迟。测速期间列表可能被编辑或删除，按下标写会写错行。 */
async function ping(list) {
  const host = settingsStore.latencyTest.host.trim();
  if (!host) {
    message.warning(t("settings.latencyTestHostRequired"));
    return false;
  }
  await Promise.all(
    list.map(async ({ _id }) => {
      let latency = -1;
      try {
        const result = await TestServer(_id, host);
        if (result.success) latency = result.latency;
      } catch {
        // 测速失败按 -1 显示
      }
      const idx = servers.value.findIndex((s) => s._id === _id);
      if (idx >= 0)
        servers.value[idx] = { ...servers.value[idx], _latency: latency };
    }),
  );
  return true;
}

async function pingAllServers() {
  pingingAll.value = true;
  try {
    if (!(await ping(servers.value))) return;
    if (settingsStore.latencyTest.sortAfterPing) {
      // 失败的排在成功的后面，没测到的排最后。界面按订阅分组显示，组内顺序跟着这里走。
      const rank = (s) =>
        s._latency === undefined ? 2e9 : s._latency < 0 ? 1e9 : s._latency;
      await saveServers(servers.value.toSorted((a, b) => rank(a) - rank(b)));
    }
    message.success(t("serverList.pingAllDone"));
  } catch (e) {
    message.error(e?.message || t("serverList.operationFailed"));
  } finally {
    pingingAll.value = false;
  }
}

function onRowMenu(item, key) {
  switch (key) {
    case "edit":
      edit.open(item);
      return;
    case "ping":
      ping([item]);
      return;
    case "delete":
      Modal.confirm({
        title: t("serverList.deleteTitle"),
        content: `${t("serverList.deleteContentPrefix")}${item.remark || item.host}${t("serverList.deleteContentSuffix")}`,
        okType: "danger",
        okText: t("serverList.deleteOkText"),
        cancelText: t("serverList.deleteCancelText"),
        async onOk() {
          try {
            await saveServers(servers.value.filter((s) => s._id !== item._id));
          } catch (e) {
            message.error(e?.message || t("serverList.operationFailed"));
            return;
          }
          dropMissingSelection();
          message.success(t("serverList.deleteSuccess"));
        },
      });
  }
}

// --- 新增 / 编辑 ---

const edit = reactive({
  visible: false,
  loading: false,
  editingId: "",
  form: {
    host: "",
    remark: "",
    username: "",
    password: "",
    protocol: "socks5",
  },
  // 用 getter 而不是字面量：字面量里的 t() 只在 setup 时求值一次，
  // 切换语言后校验提示会停留在旧语言。
  get rules() {
    return {
      host: [
        { required: true, message: t("serverList.validateHostRequired") },
        {
          // IPv4/域名: host:port；IPv6: [addr]:port
          pattern: /^(\[[^\]]+\]|[^:[\]]+):\d{1,5}$/,
          message: t("serverList.validateHostFormat"),
        },
      ],
      protocol: [
        { required: true, message: t("serverList.validateProtocolRequired") },
      ],
    };
  },

  open(server = null) {
    edit.editingId = server?._id ?? "";
    edit.form.host = server?.host ?? "";
    edit.form.remark = server?.remark ?? "";
    edit.form.username = server?.username ?? "";
    edit.form.password = server?.password ?? "";
    edit.form.protocol = server?.protocol ?? "socks5";
    edit.visible = true;
  },

  async submit() {
    try {
      await editRef.value.validate();
    } catch {
      return;
    }
    const current = servers.value.find((s) => s._id === edit.editingId);
    const payload = extendServerItem({
      host: edit.form.host.trim(),
      remark: edit.form.remark.trim(),
      username: edit.form.username.trim(),
      password: edit.form.password,
      protocol: edit.form.protocol,
      ...(current?.subscriptionId
        ? { subscriptionId: current.subscriptionId }
        : {}),
    });

    // _id 由 protocol/账号/host 派生，两条记录撞上之后编辑和删除都会认错行。
    if (
      servers.value.some(
        (s) => s._id === payload._id && s._id !== edit.editingId,
      )
    ) {
      message.error(t("serverList.duplicateServer"));
      return;
    }

    const wasSelected = edit.editingId && edit.editingId === selectedId.value;
    edit.loading = true;
    try {
      await saveServers(
        current
          ? servers.value.map((s) => (s === current ? payload : s))
          : [...servers.value, payload],
      );
    } catch (e) {
      message.error(e?.message || t("serverList.operationFailed"));
      return;
    } finally {
      edit.loading = false;
    }
    if (wasSelected) serverStore.selectedServer = stripForStorage(payload);
    message.success(
      current ? t("serverList.updateSuccess") : t("serverList.addSuccess"),
    );
    edit.visible = false;
  },
});

// --- 订阅：每个订阅只替换自己导入的节点，手动添加的和其他订阅的留下 ---

const sub = reactive({
  visible: false,
  loading: false,
  editingId: "",
  type: "Prism",
  url: "",
  remark: "",
});

function openSubscribe(s = null) {
  sub.editingId = s?.id ?? "";
  sub.type = s?.type ?? "Prism";
  sub.url = s?.url ?? "";
  sub.remark = s?.remark ?? "";
  sub.visible = true;
}

async function importSubscription({ id, type, url }) {
  const parsed = await ConvertSubscription(url, type);
  await saveServers([
    ...servers.value.filter((s) => s.subscriptionId !== id),
    ...parsed.map((s) => ({ ...s, subscriptionId: id })),
  ]);
  dropMissingSelection();
}

async function submitSubscribe() {
  const saved = {
    id: sub.editingId || crypto.randomUUID(),
    type: sub.type,
    url: sub.url.trim(),
    remark: sub.remark.trim(),
  };
  if (!saved.url) {
    message.warning(t("serverList.subscribeURLRequired"));
    return;
  }
  const next = sub.editingId
    ? subscriptions.value.map((s) => (s.id === saved.id ? saved : s))
    : [...subscriptions.value, saved];
  sub.loading = true;
  try {
    await importSubscription(saved);
    await Storage.SetSubscriptions(next);
    subscriptions.value = next;
    sub.visible = false;
    message.success(t("serverList.subscribeImported"));
  } catch (e) {
    message.error(e?.message || t("serverList.operationFailed"));
  } finally {
    sub.loading = false;
  }
}

async function onSubMenu(s, key) {
  switch (key) {
    case "edit":
      openSubscribe(s);
      return;
    case "refresh":
      refreshingId.value = s.id;
      try {
        await importSubscription(s);
        message.success(t("serverList.subscribeImported"));
      } catch (e) {
        message.error(e?.message || t("serverList.operationFailed"));
      } finally {
        refreshingId.value = "";
      }
      return;
    case "delete":
      Modal.confirm({
        title: t("serverList.subscribeDeleteTitle"),
        content: t("serverList.subscribeDeleteContent"),
        okType: "danger",
        okText: t("serverList.deleteOkText"),
        cancelText: t("serverList.deleteCancelText"),
        async onOk() {
          const next = subscriptions.value.filter((x) => x.id !== s.id);
          try {
            await saveServers(
              servers.value.filter((n) => n.subscriptionId !== s.id),
            );
            await Storage.SetSubscriptions(next);
          } catch (e) {
            message.error(e?.message || t("serverList.operationFailed"));
            return;
          }
          subscriptions.value = next;
          dropMissingSelection();
          message.success(t("serverList.deleteSuccess"));
        },
      });
  }
}

onMounted(async () => {
  try {
    servers.value = (await Storage.GetServers()).map(extendServerItem);
    subscriptions.value = await Storage.GetSubscriptions();
  } catch {
    message.error(t("serverList.loadFailed"));
  }
  proxySchemes.value = await ProxyScheme();
});
</script>

<style scoped lang="scss">
.server-panel {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid v-bind("token.colorBorderSecondary");
  border-radius: 10px;
  background: v-bind("token.colorBgContainer");

  .panel-head {
    flex-shrink: 0;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    min-height: 40px;
    padding: 0 8px 0 14px;
    border-bottom: 1px solid v-bind("token.colorBorderSecondary");
    font-size: 14px;
    font-weight: 600;
  }

  .panel-head-actions {
    display: flex;
    align-items: center;
    gap: 2px;
  }

  .panel-head-actions button,
  .more {
    width: 28px;
    height: 28px;
    flex-shrink: 0;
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

    // 和 antd 图标一样占 1em；各 SVG 的 viewBox 已裁到图形占框 80%，和 PlusOutlined 一致。
    .head-icon {
      width: 1em;
      height: 1em;
    }
  }

  .list {
    flex: 1;
    min-height: 0;
    display: flex;
    flex-direction: column;
    gap: 8px;
    padding: 8px;
    overflow: hidden auto;
  }

  .group {
    flex-shrink: 0;
    overflow: hidden;
    border-radius: 10px;
    background: v-bind("token.colorFillQuaternary");
  }

  .sub-head {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 8px 4px 8px 12px;
    cursor: pointer;

    .chevron {
      flex-shrink: 0;
      font-size: 12px;
      color: v-bind("token.colorTextSecondary");
    }

    .sub-main {
      flex: 1;
      min-width: 0;
    }

    .sub-title,
    .sub-url {
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    .sub-title {
      font-size: 13px;
      font-weight: 600;
    }

    .sub-url {
      margin-top: 2px;
      font-size: 12px;
      color: v-bind("token.colorTextSecondary");
    }

    .sub-count {
      flex-shrink: 0;
      font-size: 12px;
      color: v-bind("token.colorTextSecondary");
    }
  }

  .sub-head + :deep(.node),
  :deep(.node + .node) {
    border-top: 1px solid v-bind("token.colorBorderSecondary");
  }

  .empty {
    flex: 1;
    min-height: 120px;
    display: flex;
    align-items: center;
    justify-content: center;
  }
}
</style>

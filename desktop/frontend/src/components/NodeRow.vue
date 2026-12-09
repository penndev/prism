<template>
  <!-- 勾选框的 change 会自己发出 pick。点在框上时这一行不能再发，否则会把勾选翻回去。 -->
  <div
    class="node"
    :class="{ active: active && !checking }"
    @click="!$event.target.closest('.ant-checkbox-wrapper') && $emit('pick')"
  >
    <a-checkbox
      v-if="checking"
      class="check"
      :checked="checked"
      @change="$emit('pick')"
    />
    <span v-else class="accent" :class="{ on: active }" />
    <div class="node-main">
      <div class="node-name" :title="item.remark || item.host">
        {{ item.remark || item.host }}
      </div>
      <div class="node-proto">{{ item.protocol }}</div>
    </div>
    <span v-if="item._latency !== undefined" class="latency-inline">
      <span
        v-if="item._latency >= 0"
        :class="
          item._latency < 100
            ? 'latency-good'
            : item._latency < 300
              ? 'latency-medium'
              : 'latency-bad'
        "
      >
        {{ item._latency }}ms
      </span>
      <span v-else class="latency-error">{{ t("serverList.pingFailed") }}</span>
    </span>
    <a-dropdown v-if="!checking" :trigger="['click']">
      <button type="button" class="more" @click.stop>
        <MoreOutlined />
      </button>
      <template #overlay>
        <a-menu @click="({ key }) => $emit('menu', key)">
          <a-menu-item key="edit">{{ t("serverList.editTitle") }}</a-menu-item>
          <a-menu-item key="ping">{{ t("serverList.ping") }}</a-menu-item>
          <a-menu-item key="delete" danger>{{
            t("serverList.deleteOkText")
          }}</a-menu-item>
        </a-menu>
      </template>
    </a-dropdown>
  </div>
</template>

<script setup>
import { MoreOutlined } from "@ant-design/icons-vue";
import { theme } from "ant-design-vue";
import { t } from "@/locale";

defineProps({
  item: { type: Object, required: true },
  active: { type: Boolean, required: true },
  checking: { type: Boolean, default: false },
  checked: { type: Boolean, default: false },
});
defineEmits(["pick", "menu"]);

const { token } = theme.useToken();
</script>

<style scoped lang="scss">
.node {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 52px;
  padding: 8px 4px 8px 12px;
  cursor: pointer;

  &.active {
    background: v-bind("token.colorPrimaryBgHover");
  }
}

.accent {
  flex-shrink: 0;
  width: 3px;
  height: 28px;
  border-radius: 2px;
  background: transparent;

  &.on {
    background: v-bind("token.colorPrimary");
  }
}

.check {
  flex-shrink: 0;
  margin-inline-end: 0;
}

.node-main {
  flex: 1;
  min-width: 0;
}

.node-name {
  overflow: hidden;
  font-size: 14px;
  font-weight: 500;
  line-height: 1.5;
  padding-bottom: 2px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.node-proto {
  margin-top: 2px;
  font-size: 12px;
  font-weight: 400;
  color: v-bind("token.colorTextSecondary");
}

.latency-inline {
  flex-shrink: 0;
  font-weight: 500;
  font-size: 12px;

  .latency-good {
    color: #52c41a;
  }

  .latency-medium {
    color: #faad14;
  }

  .latency-bad,
  .latency-error {
    color: #ff4d4f;
  }
}

.more {
  flex-shrink: 0;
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
  font-size: 16px;
  cursor: pointer;

  &:hover {
    background: v-bind("token.colorFillAlter");
    color: v-bind("token.colorText");
  }
}
</style>

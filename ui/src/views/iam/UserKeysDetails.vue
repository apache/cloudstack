// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// with the License.  You may obtain a copy of the License at
//
//   http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.

<template>
  <div>
    <a-alert type="warning" show-icon :message="$t('message.save.secretkey')" style="margin-bottom: 15px" />
    <div v-for="key in ['apikey', 'secretkey']" :key="key" style="margin-bottom: 15px">
      <strong>
        {{ $t('label.' + key) }}
        <tooltip-button
          tooltipPlacement="right"
          :tooltip="$t('label.copy') + ' ' + $t('label.' + key)"
          icon="CopyOutlined"
          type="dashed"
          size="small"
          @onClick="$message.success($t('label.copied.clipboard'))"
          :copyResource="userkeys[key]" />
      </strong>
      <div style="word-break: break-all">{{ userkeys[key] }}</div>
    </div>
  </div>
</template>

<script>
import TooltipButton from '@/components/widgets/TooltipButton'

export default {
  name: 'UserKeysDetails',
  components: {
    TooltipButton
  },
  props: {
    userkeys: {
      type: Object,
      required: true
    }
  }
}
</script>

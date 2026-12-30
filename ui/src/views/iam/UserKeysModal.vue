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
  <a-modal
    v-if="userkeys"
    :visible="true"
    :closable="true"
    :maskClosable="false"
    :title="$t('label.apikeypairs')"
    centered
    @cancel="$emit('close')">
    <user-keys-details :userkeys="userkeys" />
    <template #footer>
      <a-button type="primary" @click="$emit('close')">{{ $t('label.close') }}</a-button>
    </template>
  </a-modal>
</template>

<script>
import UserKeysDetails from '@/views/iam/UserKeysDetails.vue'

export default {
  name: 'UserKeysModal',
  components: {
    UserKeysDetails
  },
  props: {
    userkeys: {
      type: Object,
      default: null
    }
  },
  emits: ['close']
}
</script>

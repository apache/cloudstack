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
  <div class="form-layout">
    <template v-if="userkeys">
      <user-keys-details :userkeys="userkeys" />
      <div :span="24" class="action-button">
        <a-button type="primary" @click="closeAction">{{ $t('label.close') }}</a-button>
      </div>
    </template>
    <a-spin v-else :spinning="submitting">
      <a-alert type="warning" :message="$t('message.generate.keys')" style="margin-bottom: 15px" />
      <div :span="24" class="action-button">
        <a-button @click="closeAction">{{ $t('label.cancel') }}</a-button>
        <a-button type="primary" :loading="submitting" @click="handleSubmit">{{ $t('label.ok') }}</a-button>
      </div>
    </a-spin>
  </div>
</template>

<script>
import { postAPI } from '@/api'
import UserKeysDetails from '@/views/iam/UserKeysDetails.vue'

export default {
  name: 'GenerateUserKeys',
  components: {
    UserKeysDetails
  },
  props: {
    resource: {
      type: Object,
      required: true
    }
  },
  emits: ['refresh-data', 'close-action'],
  data () {
    return {
      submitting: false,
      userkeys: null
    }
  },
  deactivated () {
    this.userkeys = null
  },
  methods: {
    handleSubmit () {
      if (this.submitting) return
      this.submitting = true
      postAPI('registerUserKeys', { id: this.resource.id }).then(json => {
        this.userkeys = json.registeruserkeysresponse.userkeys
      }).catch(error => {
        this.$notifyError(error)
      }).finally(() => {
        this.submitting = false
      })
    },
    closeAction () {
      const generated = !!this.userkeys
      this.userkeys = null
      this.$emit('close-action')
      if (generated) {
        this.$emit('refresh-data')
      }
    }
  }
}
</script>

<style scoped lang="less">
.form-layout {
  width: 80vw;

  @media (min-width: 600px) {
    width: 450px;
  }
}
</style>

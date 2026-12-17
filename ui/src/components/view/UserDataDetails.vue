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
    <div v-for="(value, key) in details" :key="key">
      {{ key }} = {{ revealed ? revealed[key] : value }}
    </div>
    <a-button
      v-if="sensitiveKeys.length > 0"
      type="link"
      size="small"
      style="padding: 0"
      :loading="loading"
      @click="toggle">
      <template #icon>
        <eye-invisible-outlined v-if="revealed" />
        <eye-outlined v-else />
      </template>
      {{ revealed ? $t('label.hide') : $t('label.reveal') }}
    </a-button>
  </div>
</template>

<script>
import { getAPI } from '@/api'
import { parseUserDataDetails } from '@/utils/userdata'

export default {
  name: 'UserDataDetails',
  props: {
    userDataDetails: {
      type: String,
      default: ''
    },
    sensitiveParams: {
      type: String,
      default: ''
    },
    virtualMachineId: {
      type: String,
      default: null
    },
    vmProfileId: {
      type: String,
      default: null
    }
  },
  data () {
    return {
      revealed: null,
      loading: false
    }
  },
  computed: {
    details () {
      return parseUserDataDetails(this.userDataDetails)
    },
    sensitiveKeys () {
      return (this.sensitiveParams || '').split(',').map(k => k.trim()).filter(k => k in this.details)
    }
  },
  watch: {
    userDataDetails () {
      this.revealed = null
    }
  },
  methods: {
    toggle () {
      if (this.revealed) {
        this.revealed = null
        return
      }
      const params = this.virtualMachineId ? { virtualmachineid: this.virtualMachineId } : { vmprofileid: this.vmProfileId }
      this.loading = true
      getAPI('getUserDataDetails', params).then(json => {
        this.revealed = parseUserDataDetails(json?.getuserdatadetailsresponse?.userdatadetails?.userdatadetails)
      }).catch(error => {
        this.$notifyError(error)
      }).finally(() => {
        this.loading = false
      })
    }
  }
}
</script>

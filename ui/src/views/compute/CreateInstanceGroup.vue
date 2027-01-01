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
  <div class="form-layout" v-ctrl-enter="handleSubmit">
    <a-spin :spinning="loading">
      <a-form ref="groupForm" :model="form" layout="vertical" @finish="handleSubmit">
        <a-form-item
          name="name"
          :rules="[{ required: true, whitespace: true, message: $t('message.error.name') }]">
          <template #label>
            <tooltip-label :title="$t('label.name')" :tooltip="apiParams.name.description"/>
          </template>
          <a-input v-model:value="form.name" :placeholder="apiParams.name.description" v-focus="true" />
        </a-form-item>
      </a-form>
      <ownership-selection
        v-if="canChooseOwner"
        ref="ownership"
        :showOwnerTypeField="false"
        @fetch-owner="setOwner" />
      <div class="action-button">
        <a-button @click="$emit('close-action')">{{ $t('label.cancel') }}</a-button>
        <a-button ref="submit" type="primary" :loading="loading" @click="handleSubmit">
          {{ $t('label.ok') }}
        </a-button>
      </div>
    </a-spin>
  </div>
</template>

<script>
import { postAPI } from '@/api'
import TooltipLabel from '@/components/widgets/TooltipLabel'
import OwnershipSelection from '@/views/compute/wizard/OwnershipSelection'

export default {
  name: 'CreateInstanceGroup',
  components: { TooltipLabel, OwnershipSelection },
  beforeCreate () {
    this.apiParams = this.$getApiParams('createInstanceGroup')
  },
  data () {
    return {
      form: { name: '' },
      owner: null,
      loading: false
    }
  },
  computed: {
    canChooseOwner () {
      const { userInfo, project, apis } = this.$store.getters
      return !project?.id && ['Admin', 'DomainAdmin'].includes(userInfo.roletype) &&
        'listDomains' in apis && 'listAccounts' in apis
    }
  },
  methods: {
    setOwner ({ selectedDomain, selectedAccount }) {
      this.owner = selectedDomain && selectedAccount
        ? { domainid: selectedDomain, account: selectedAccount }
        : null
    },
    async handleSubmit () {
      if (this.loading) return
      this.loading = true
      try {
        const { name } = await this.$refs.groupForm.validate()
        const params = { name }
        if (this.canChooseOwner) {
          // A new domain may still be loading accounts or may have failed to load them.
          const picker = this.$refs.ownership
          if (!this.owner || picker.loading || picker.selectedDomain !== this.owner.domainid) {
            this.$message.error(this.$t('label.account') + ': ' + this.$t('label.required'))
            return
          }
          Object.assign(params, this.owner)
        }
        await postAPI('createInstanceGroup', params)
        this.$message.success(this.$t('label.new.instance.group') + ' - ' + name)
        this.$emit('refresh-data')
        this.$emit('close-action')
      } catch (error) {
        if (!error.errorFields) {
          this.$notifyError(error)
        }
      } finally {
        this.loading = false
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

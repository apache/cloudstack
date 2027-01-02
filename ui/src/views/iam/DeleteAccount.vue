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
  <a-form
    class="form"
    :ref="formRef"
    :model="form"
    :rules="rules"
    layout="vertical"
    @finish="handleSubmit"
    v-ctrl-enter="handleSubmit"
   >
    <div style="margin-bottom: 10px">
      <a-alert type="warning">
        <template #message>
          <div v-html="$t('message.delete.account.warning')"></div>
        </template>
    </a-alert>
    </div>
    <div style="margin-bottom: 10px">
      <a-spin v-if="loadingResources" />
      <a-descriptions v-else-if="resourceCounts.length" :title="$t('label.resources')" size="small" :column="1" bordered>
        <a-descriptions-item v-for="item in resourceCounts" :key="item.label" :label="$t(item.label)">
          {{ item.value }}
        </a-descriptions-item>
      </a-descriptions>
      <a-alert v-else type="warning" :message="$t('label.resources') + ': ' + $t('label.unavailable')" />
    </div>
    <div style="margin-bottom: 10px">
      <a-alert>
        <template #message>
          <div v-html="$t('message.delete.account.confirm')"></div>
        </template>
      </a-alert>
    </div>
    <a-form-item name="name" ref="name">
      <a-input
        v-model:value="form.name"
        :placeholder="$t('label.enter.account.name')"
        style="width: 100%"/>
    </a-form-item>
    <p v-if="error" class="error">{{ error }}</p>
    <div :span="24" class="actions">
      <a-button @click="closeModal">{{ $t('label.cancel') }}</a-button>
      <a-button type="primary" ref="submit" :disabled="loadingResources" @click="handleSubmit">{{ $t('label.ok') }}</a-button>
    </div>
  </a-form>
</template>

<script>
import { ref, reactive } from 'vue'
import { getAPI, postAPI } from '@/api'

export default {
  name: 'DeleteAccount',
  props: {
    resource: {
      type: Object,
      required: true
    }
  },
  data () {
    return {
      account: null,
      loadingResources: false,
      error: '',
      isDeleting: false
    }
  },
  computed: {
    resourceCounts () {
      const fields = {
        vmtotal: 'label.instances',
        vmrunning: 'label.running.vms',
        vmstopped: 'label.stopped.vms',
        volumetotal: 'label.volumes',
        snapshottotal: 'label.snapshots',
        networktotal: 'label.networks',
        vpctotal: 'label.vpcs',
        iptotal: 'label.public.ips',
        templatetotal: 'label.templates',
        backuptotal: 'label.backups',
        buckettotal: 'label.buckets'
      }
      return Object.entries(fields)
        .filter(([field]) => this.account?.[field] != null)
        .map(([field, label]) => ({ label, value: this.account[field] }))
    }
  },
  created () {
    this.initForm()
    this.fetchResourceCounts()
  },
  methods: {
    async fetchResourceCounts () {
      this.loadingResources = true
      try {
        const { listaccountsresponse } = await getAPI('listAccounts', {
          id: this.resource.id,
          details: 'resource',
          listall: true
        })
        this.account = listaccountsresponse.account?.find(account => account.id === this.resource.id)
      } catch {
        this.account = null
      } finally {
        this.loadingResources = false
      }
    },
    initForm () {
      this.formRef = ref()
      this.form = reactive({})
      this.rules = reactive({
        name: [{ required: true, message: this.$t('label.required') }]
      })
    },
    closeModal () {
      this.$emit('close-action')
    },
    handleSubmit (e) {
      e.preventDefault()
      if (this.isDeleting || this.loadingResources) return
      this.formRef.value.validate().then(async () => {
        if (this.form.name !== this.resource.name) {
          this.error = `${this.$t('message.error.account.delete.name.mismatch')}`
          return
        }
        if (this.hasActiveResources) {
          return
        }
        this.isDeleting = true
        // Store the account ID and name before we close the modal
        const accountId = this.resource.id
        const accountName = this.resource.name
        // Close the modal first
        this.closeModal()
        // Immediately navigate to the accounts page to avoid "unable to find account" errors
        this.$router.push({ path: '/account' })
          .then(() => {
            // After successful navigation, start the deletion job
            postAPI('deleteAccount', {
              id: accountId
            }).then(response => {
              this.$pollJob({
                jobId: response.deleteaccountresponse.jobid,
                title: this.$t('label.action.delete.account'),
                description: accountId,
                successMessage: `${this.$t('message.delete.account.success')} - ${accountName}`,
                errorMessage: `${this.$t('message.delete.account.failed')} - ${accountName}`,
                loadingMessage: `${this.$t('message.delete.account.processing')} - ${accountName}`,
                catchMessage: this.$t('error.fetching.async.job.result')
              })
            }).catch(error => {
              this.$notifyError(error)
              this.isDeleting = false
            })
          })
          .catch(err => {
            console.error('Navigation failed:', err)
            this.isDeleting = false
            // If navigation fails, still try to delete the account
            // but don't navigate afterwards
            postAPI('deleteAccount', {
              id: accountId
            }).then(response => {
              this.$pollJob({
                jobId: response.deleteaccountresponse.jobid,
                title: this.$t('label.action.delete.account'),
                description: accountId,
                successMessage: `${this.$t('message.delete.account.success')} - ${accountName}`,
                errorMessage: `${this.$t('message.delete.account.failed')} - ${accountName}`,
                loadingMessage: `${this.$t('message.delete.account.processing')} - ${accountName}`,
                catchMessage: this.$t('error.fetching.async.job.result')
              })
            }).catch(error => {
              this.$notifyError(error)
            })
          })
      }).catch((error) => {
        this.formRef.value.scrollToField(error.errorFields[0].name)
      })
    }
  }
}
</script>

<style lang="scss" scoped>
.form {
  width: 80vw;
  @media (min-width: 500px) {
    width: 400px;
  }
}
.actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 20px;
  button {
    &:not(:last-child) {
      margin-right: 10px;
    }
  }
}
.error {
  color: red;
  margin-top: 10px;
}
</style>

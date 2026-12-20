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
    <a-card v-if="canChooseOwner" style="margin-bottom: 12px">
      <a-checkbox v-model:checked="assignAccount" @change="owner = null">
        {{ $t('label.assign.instance.another') }}
      </a-checkbox>
      <ownership-selection
        v-if="assignAccount"
        :showOwnerTypeField="false"
        @owner-changing="owner = null"
        @fetch-owner="selectOwner" />
    </a-card>
    <!-- Remount the form so selections and pending lookups cannot leak across owners. -->
    <deploy-vnf-appliance
      v-if="!choosingOwner || owner"
      :key="choosingOwner ? owner.domainid + ':' + owner.account : 'self'"
      v-bind="$attrs"
      :owner="choosingOwner ? owner : undefined" />
  </div>
</template>

<script>
import DeployVnfAppliance from './DeployVnfAppliance'
import OwnershipSelection from './wizard/OwnershipSelection'

export default {
  name: 'VnfDeploymentWizard',
  components: { DeployVnfAppliance, OwnershipSelection },
  inheritAttrs: false,
  data () {
    return {
      assignAccount: false,
      owner: null
    }
  },
  computed: {
    canChooseOwner () {
      const { userInfo, project, apis } = this.$store.getters
      return userInfo.roletype !== 'User' && !project?.id && 'listDomains' in apis && 'listAccounts' in apis
    },
    choosingOwner () {
      return this.canChooseOwner && this.assignAccount
    }
  },
  methods: {
    selectOwner ({ selectedDomain, selectedAccount }) {
      this.owner = selectedDomain && selectedAccount
        ? { domainid: selectedDomain, account: selectedAccount }
        : null
    }
  }
}
</script>

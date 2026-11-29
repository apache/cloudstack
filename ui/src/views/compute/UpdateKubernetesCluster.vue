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
      <a-alert type="info" :message="$t('message.kubernetes.cluster.update')" />
      <br />
      <a-form
        :ref="formRef"
        :model="form"
        :rules="rules"
        @finish="handleSubmit"
        layout="vertical">
        <div v-for="nodeType in nodeTypes" :key="nodeType">
          <a-divider orientation="left">{{ $t('label.cks.cluster.' + nodeType + '.nodes') }}</a-divider>
          <a-form-item :name="nodeType + 'offeringid'" :ref="nodeType + 'offeringid'">
            <template #label>
              <tooltip-label :title="$t('label.cks.cluster.' + nodeType + '.nodes.offeringid')" :tooltip="apiParams.nodeofferings.description"/>
            </template>
            <a-select
              v-model:value="form[nodeType + 'offeringid']"
              showSearch
              optionFilterProp="label"
              :filterOption="filterOption"
              :loading="serviceOfferingLoading"
              :placeholder="$t('label.cks.cluster.' + nodeType + '.nodes.offeringid')">
              <a-select-option v-for="opt in offeringOptions(nodeType)" :key="opt.id" :label="opt.name">
                {{ opt.name }}
              </a-select-option>
            </a-select>
          </a-form-item>
          <a-form-item v-if="templateNodeTypes.includes(nodeType)" :name="nodeType + 'templateid'" :ref="nodeType + 'templateid'">
            <template #label>
              <tooltip-label :title="$t('label.cks.cluster.' + nodeType + '.nodes.templateid')" :tooltip="apiParams.nodetemplates.description"/>
            </template>
            <a-select
              v-model:value="form[nodeType + 'templateid']"
              showSearch
              optionFilterProp="label"
              :filterOption="filterOption"
              :loading="templateLoading"
              :placeholder="$t('label.cks.cluster.' + nodeType + '.nodes.templateid')">
              <a-select-option v-for="opt in templateOptions(nodeType)" :key="opt.id" :label="opt.name">
                {{ opt.name }}
              </a-select-option>
            </a-select>
          </a-form-item>
          <a-form-item :name="nodeType + 'rootdisksize'" :ref="nodeType + 'rootdisksize'">
            <template #label>
              <tooltip-label :title="$t('label.cks.cluster.' + nodeType + '.nodes.rootdisksize')" :tooltip="apiParams.noderootdisksizes.description"/>
            </template>
            <a-input-number
              v-model:value="form[nodeType + 'rootdisksize']"
              :min="1"
              :precision="0"
              style="width: 100%"
              :placeholder="$t('label.cks.cluster.' + nodeType + '.nodes.rootdisksize')" />
          </a-form-item>
          <a-form-item :name="nodeType + 'affinitygroupids'" :ref="nodeType + 'affinitygroupids'">
            <template #label>
              <tooltip-label :title="$t('label.cks.cluster.' + nodeType + '.nodes.affinitygroupid')" :tooltip="apiParams.nodeaffinitygroups.description"/>
            </template>
            <a-select
              v-model:value="form[nodeType + 'affinitygroupids']"
              mode="multiple"
              showSearch
              optionFilterProp="label"
              :filterOption="filterOption"
              :loading="affinityGroupLoading"
              :placeholder="$t('label.cks.cluster.' + nodeType + '.nodes.affinitygroupid')">
              <a-select-option v-for="opt in affinityGroups" :key="opt.id" :label="opt.name">
                {{ opt.name }}
              </a-select-option>
            </a-select>
          </a-form-item>
        </div>
        <a-divider />
        <a-form-item v-if="canRollout" name="rollout" ref="rollout">
          <template #label>
            <tooltip-label :title="$t('label.cks.cluster.rollout')" :tooltip="apiParams.rollout.description"/>
          </template>
          <a-switch v-model:checked="form.rollout" />
        </a-form-item>
        <div v-if="form.rollout">
          <a-alert type="warning" :message="$t('message.kubernetes.cluster.update.rollout')" />
          <br />
          <a-form-item v-if="workerCount > 2" name="maxunavailable" ref="maxunavailable">
            <template #label>
              <tooltip-label :title="$t('label.cks.cluster.maxunavailable')" :tooltip="apiParams.maxunavailable.description"/>
            </template>
            <a-input-number
              v-model:value="form.maxunavailable"
              :min="1"
              :max="workerCount - 1"
              :precision="0"
              style="width: 100%" />
          </a-form-item>
        </div>
        <div :span="24" class="action-button">
          <a-button @click="closeAction">{{ $t('label.cancel') }}</a-button>
          <a-button :loading="loading" ref="submit" type="primary" @click="handleSubmit">{{ $t('label.ok') }}</a-button>
        </div>
      </a-form>
    </a-spin>
  </div>
</template>

<script>
import { ref, reactive, toRaw } from 'vue'
import { getAPI, postAPI } from '@/api'
import { isAdminOrDomainAdmin } from '@/role'
import TooltipLabel from '@/components/widgets/TooltipLabel'

export default {
  name: 'UpdateKubernetesCluster',
  components: {
    TooltipLabel
  },
  props: {
    resource: {
      type: Object,
      required: true
    }
  },
  inject: ['parentFetchData'],
  data () {
    return {
      loading: false,
      serviceOfferings: [],
      serviceOfferingLoading: false,
      templates: [],
      templateLoading: false,
      affinityGroups: [],
      affinityGroupLoading: false,
      templateNames: {},
      initial: {}
    }
  },
  beforeCreate () {
    this.apiParams = this.$getApiParams('updateKubernetesCluster')
  },
  computed: {
    nodeTypes () {
      return this.resource.etcdnodes > 0 ? ['control', 'worker', 'etcd'] : ['control', 'worker']
    },
    templateNodeTypes () {
      // control and etcd nodes keep the template they were created from, so only take one before they exist
      return (this.resource.virtualmachines || []).length === 0 ? this.nodeTypes : ['worker']
    },
    canRollout () {
      return ['Running', 'Alert'].includes(this.resource.state)
    },
    workerCount () {
      // maxunavailable counts the worker nodes CKS manages, not those added to the cluster
      return this.resource.size - (this.resource.virtualmachines || []).filter(vm => vm.isexternalnode).length
    }
  },
  created () {
    this.initForm()
    this.version = getAPI('listKubernetesSupportedVersions', { id: this.resource.kubernetesversionid })
      .then(json => json?.listkubernetessupportedversionsresponse?.kubernetessupportedversion?.[0] || {})
    this.fetchServiceOfferings()
    this.fetchTemplates()
    this.fetchAffinityGroups()
  },
  methods: {
    initForm () {
      this.formRef = ref()
      const values = {}
      for (const nodeType of this.nodeTypes) {
        values[nodeType + 'offeringid'] = this.resource[nodeType + 'offeringid'] || this.resource.serviceofferingid
        values[nodeType + 'templateid'] = this.resource[nodeType + 'templateid'] || this.resource.templateid
        values[nodeType + 'rootdisksize'] = this.resource[nodeType + 'rootdisksize']
        values[nodeType + 'affinitygroupids'] = (this.resource[nodeType + 'affinitygroupids'] || '').split(',').filter(id => id.trim() !== '')
      }
      this.initial = { ...values }
      this.form = reactive({ ...values, rollout: false, maxunavailable: 1 })
      this.rules = reactive({})
      for (const nodeType of this.nodeTypes) {
        // the groups of a node type can be replaced, not removed
        if (values[nodeType + 'affinitygroupids'].length > 0) {
          this.rules[nodeType + 'affinitygroupids'] = [{ type: 'array', required: true, message: this.$t('message.error.select') }]
        }
      }
    },
    filterOption (input, option) {
      return option.label.toLowerCase().indexOf(input.toLowerCase()) >= 0
    },
    offeringOptions (nodeType) {
      const current = this.initial[nodeType + 'offeringid']
      if (!current || this.serviceOfferings.some(o => o.id === current)) {
        return this.serviceOfferings
      }
      const name = this.resource[nodeType + 'offeringname'] || this.resource.serviceofferingname || current
      return [{ id: current, name }, ...this.serviceOfferings]
    },
    templateOptions (nodeType) {
      const current = this.initial[nodeType + 'templateid']
      if (!current || this.templates.some(t => t.id === current)) {
        return this.templates
      }
      const name = current === this.resource.templateid ? this.resource.templatename : (this.templateNames[current] || current)
      return [{ id: current, name }, ...this.templates]
    },
    ownerParams () {
      return this.resource.projectid ? { projectid: this.resource.projectid } : { domainid: this.resource.domainid, account: this.resource.account }
    },
    fetchServiceOfferings () {
      this.serviceOfferingLoading = true
      this.version.then(version => {
        return getAPI('listServiceOfferings', { cpunumber: version.mincpunumber, memory: version.minmemory, zoneid: this.resource.zoneid, ...this.ownerParams() })
      }).then(json => {
        const offerings = json?.listserviceofferingsresponse?.serviceoffering || []
        this.serviceOfferings = offerings.filter(o => o.iscustomized === false).map(o => ({ id: o.id, name: o.name || o.description }))
      }).catch(error => {
        this.$notifyError(error)
      }).finally(() => {
        this.serviceOfferingLoading = false
      })
    },
    fetchTemplates () {
      this.templateLoading = true
      // the templates the owner of the cluster can deploy, as the API checks the owner too
      Promise.all([
        getAPI('listTemplates', { templatefilter: 'executable', forcks: true, isready: true, zoneid: this.resource.zoneid, ...this.ownerParams() }),
        this.version
      ]).then(([json, version]) => {
        // the API refuses a template for another hypervisor than the nodes, or another architecture than the Kubernetes ISO
        const node = (this.resource.virtualmachines || []).find(vm => !vm.isexternalnode) || {}
        this.templates = (json?.listtemplatesresponse?.template || [])
          .filter(t => (!node.hypervisor || t.hypervisor === node.hypervisor) && (!version.arch || !t.arch || t.arch === version.arch))
          .map(t => ({ id: t.id, name: t.name }))
        this.fetchCurrentTemplateNames()
      }).catch(error => {
        this.$notifyError(error)
      }).finally(() => {
        this.templateLoading = false
      })
    },
    fetchCurrentTemplateNames () {
      const ids = new Set(this.templateNodeTypes.map(nodeType => this.initial[nodeType + 'templateid'])
        .filter(id => id && id !== this.resource.templateid && !this.templates.some(t => t.id === id)))
      for (const id of ids) {
        getAPI('listTemplates', { id, templatefilter: isAdminOrDomainAdmin() ? 'all' : 'executable' }).then(json => {
          const template = json?.listtemplatesresponse?.template?.[0]
          if (template) {
            this.templateNames = { ...this.templateNames, [id]: template.name }
          }
        }).catch(() => {
          // a template the caller can not list is shown by its ID
        })
      }
    },
    fetchAffinityGroups () {
      this.affinityGroupLoading = true
      getAPI('listAffinityGroups', this.ownerParams()).then(json => {
        const groups = json?.listaffinitygroupsresponse?.affinitygroup || []
        this.affinityGroups = groups.filter(group => group.type !== 'ExplicitDedication')
        // CKS gives the nodes of a dedicated domain or account their dedication group itself, and the API refuses it
        const dedicated = groups.filter(group => group.type === 'ExplicitDedication').map(group => group.id)
        for (const nodeType of this.nodeTypes) {
          const key = nodeType + 'affinitygroupids'
          this.initial[key] = this.initial[key].filter(id => !dedicated.includes(id))
          this.form[key] = this.form[key].filter(id => !dedicated.includes(id))
          if (this.initial[key].length === 0) {
            delete this.rules[key]
          }
        }
      }).catch(error => {
        this.$notifyError(error)
      }).finally(() => {
        this.affinityGroupLoading = false
      })
    },
    buildParams (values) {
      const params = { id: this.resource.id }
      const counts = {}
      const add = (map, nodeType, key, value) => {
        const index = counts[map] || 0
        params[`${map}[${index}].node`] = nodeType
        params[`${map}[${index}].${key}`] = value
        counts[map] = index + 1
      }
      for (const nodeType of this.nodeTypes) {
        const offering = values[nodeType + 'offeringid']
        if (offering && offering !== this.initial[nodeType + 'offeringid']) {
          add('nodeofferings', nodeType, 'offering', offering)
        }
        const template = values[nodeType + 'templateid']
        if (this.templateNodeTypes.includes(nodeType) && template && template !== this.initial[nodeType + 'templateid']) {
          add('nodetemplates', nodeType, 'template', template)
        }
        const size = values[nodeType + 'rootdisksize']
        if (size && size !== this.initial[nodeType + 'rootdisksize']) {
          add('noderootdisksizes', nodeType, 'size', size)
        }
        const groups = values[nodeType + 'affinitygroupids']
        const initialGroups = this.initial[nodeType + 'affinitygroupids']
        if (groups.length > 0 && (groups.length !== initialGroups.length || groups.some(id => !initialGroups.includes(id)))) {
          add('nodeaffinitygroups', nodeType, 'affinitygroup', groups.join(','))
        }
      }
      if (values.rollout) {
        params.rollout = true
        if (this.workerCount > 2 && values.maxunavailable) {
          params.maxunavailable = values.maxunavailable
        }
      }
      return params
    },
    handleSubmit (e) {
      if (e) e.preventDefault()
      if (this.loading) return
      this.loading = true
      this.formRef.value.validate().then(() => {
        const params = this.buildParams(toRaw(this.form))
        if (Object.keys(params).length === 1) {
          this.$message.warning(this.$t('message.kubernetes.cluster.update.nothing'))
          this.loading = false
          return
        }
        postAPI('updateKubernetesCluster', params).then(json => {
          this.$pollJob({
            jobId: json.updatekubernetesclusterresponse.jobid,
            title: this.$t('label.kubernetes.cluster.update'),
            description: this.resource.name,
            loadingMessage: `${this.$t('label.kubernetes.cluster.update')} ${this.resource.name} ${this.$t('label.in.progress')}`,
            catchMessage: this.$t('error.fetching.async.job.result'),
            successMessage: `${this.$t('message.success.update.kubernetes.cluster')} ${this.resource.name}`,
            successMethod: () => this.parentFetchData(),
            errorMethod: () => this.parentFetchData()
          })
          this.closeAction()
        }).catch(error => {
          this.$notifyError(error)
        }).finally(() => {
          this.loading = false
        })
      }).catch(error => {
        this.loading = false
        if (error?.errorFields) {
          this.formRef.value.scrollToField(error.errorFields[0].name)
        } else {
          this.$notifyError(error)
        }
      })
    },
    closeAction () {
      this.$emit('close-action')
    }
  }
}
</script>

<style scoped lang="less">
  .form-layout {
    width: 80vw;

    @media (min-width: 600px) {
      width: 500px;
    }
  }
</style>

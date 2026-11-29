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
  <a-card :title="$t('label.cks.cluster.node.settings')" size="small" style="margin-top: 12px">
    <a-table
      size="small"
      :columns="columns"
      :dataSource="rows"
      :pagination="false"
      :scroll="{ x: true }"
      rowKey="nodetype">
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'outofdate'">
          <a-tag v-if="record.outofdate > 0" color="orange">{{ record.outofdate }}</a-tag>
          <span v-else>0</span>
        </template>
      </template>
    </a-table>
  </a-card>
</template>

<script>
import { getAPI } from '@/api'
import { isAdminOrDomainAdmin } from '@/role'

export default {
  name: 'KubernetesNodeTypeSettings',
  props: {
    resource: {
      type: Object,
      required: true
    }
  },
  data () {
    return {
      templateNames: {}
    }
  },
  computed: {
    columns () {
      return [
        { key: 'nodetype', title: this.$t('label.type'), dataIndex: 'nodetype' },
        { key: 'count', title: this.$t('label.cks.cluster.node.count'), dataIndex: 'count' },
        { key: 'offering', title: this.$t('label.serviceofferingname'), dataIndex: 'offering' },
        { key: 'template', title: this.$t('label.template'), dataIndex: 'template' },
        { key: 'rootdisksize', title: this.$t('label.rootdisksize'), dataIndex: 'rootdisksize' },
        { key: 'affinitygroups', title: this.$t('label.affinity.groups'), dataIndex: 'affinitygroups' },
        { key: 'outofdate', title: this.$t('label.cks.cluster.nodes.out.of.date'), dataIndex: 'outofdate' }
      ]
    },
    nodeTypes () {
      return this.resource.etcdnodes > 0 ? ['control', 'worker', 'etcd'] : ['control', 'worker']
    },
    rows () {
      // the nodes added to the cluster by hand do not take the settings of a node type
      const external = (this.resource.virtualmachines || []).filter(vm => vm.isexternalnode).length
      const counts = { control: this.resource.controlnodes, worker: this.resource.size - external, etcd: this.resource.etcdnodes }
      return this.nodeTypes.map(nodeType => {
        const templateId = this.resource[nodeType + 'templateid'] || this.resource.templateid
        return {
          nodetype: this.$t('label.cks.cluster.' + nodeType + '.nodes'),
          count: counts[nodeType],
          offering: this.resource[nodeType + 'offeringname'] || this.resource.serviceofferingname,
          template: this.templateName(templateId),
          rootdisksize: this.resource[nodeType + 'rootdisksize'] || '-',
          affinitygroups: this.resource[nodeType + 'affinitygroupnames'] || '-',
          outofdate: this.resource[nodeType + 'nodesoutofdate'] || 0
        }
      })
    }
  },
  watch: {
    resource: {
      handler () {
        this.fetchTemplateNames()
      },
      immediate: true
    }
  },
  methods: {
    templateName (id) {
      if (id === this.resource.templateid) {
        return this.resource.templatename
      }
      return this.templateNames[id] || id
    },
    fetchTemplateNames () {
      const ids = new Set(this.nodeTypes.map(nodeType => this.resource[nodeType + 'templateid'])
        .filter(id => id && id !== this.resource.templateid && !(id in this.templateNames)))
      for (const id of ids) {
        // shown by its ID until the name is known, and not asked for again on the next refresh
        this.templateNames = { ...this.templateNames, [id]: id }
        getAPI('listTemplates', { id, templatefilter: isAdminOrDomainAdmin() ? 'all' : 'executable' }).then(json => {
          const template = json?.listtemplatesresponse?.template?.[0]
          if (template) {
            this.templateNames = { ...this.templateNames, [id]: template.name }
          }
        }).catch(() => {
          // a template the caller can not list is shown by its ID
        })
      }
    }
  }
}
</script>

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

import DeployVnfAppliance from '@/views/compute/DeployVnfAppliance'
import VnfDeploymentWizard from '@/views/compute/VnfDeploymentWizard'
import { getAPI, postAPI } from '@/api'
import store from '@/store'

jest.mock('@/api', () => ({ getAPI: jest.fn(), postAPI: jest.fn() }))
jest.mock('@/store', () => ({ getters: { userInfo: { account: 'admin', domainid: 'root' }, project: {} } }))
jest.mock('@/views/compute/wizard/OwnershipSelection', () => ({}))
jest.mock('@/components/view/InfoCard', () => ({}))
jest.mock('@/components/view/InstanceNicsNetworkSelectListView.vue', () => ({}))
jest.mock('@/components/widgets/BlockRadioGroupSelect', () => ({}))
jest.mock('@/components/widgets/TooltipLabel', () => ({}))
jest.mock('@/components/view/ResourceIcon', () => ({}))
jest.mock('@/utils/mixin.js', () => ({ mixin: {}, mixinDevice: {} }))
jest.mock('@views/compute/wizard/DeployButtons', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/ZoneBlockRadioGroupSelect.vue', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/ComputeOfferingSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/ComputeSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/DiskOfferingSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/DiskSizeSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/MultiDiskSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/TemplateIsoSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/OsBasedImageSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/AffinityGroupSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/NetworkSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/NetworkConfiguration', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/SshKeyPairSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/UserDataSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/SecurityGroupSelection', () => ({}), { virtual: true })
jest.mock('@views/compute/wizard/VnfNicsSelection.vue', () => ({}), { virtual: true })

describe('VNF deployment owner', () => {
  const owner = { domainid: 'tenant-domain', account: 'tenant' }

  it.each([
    ['Admin', {}, true],
    ['DomainAdmin', {}, true],
    ['User', {}, false],
    ['Admin', { id: 'project' }, false]
  ])('offers assignment to %s in the appropriate view (%j)', (roletype, project, expected) => {
    const getters = { userInfo: { roletype }, project, apis: { listDomains: {}, listAccounts: {} } }
    expect(VnfDeploymentWizard.computed.canChooseOwner.call({ $store: { getters } })).toBe(expected)
  })

  it('requires an account and domain together and discards an incomplete selection', () => {
    const vm = VnfDeploymentWizard.data()
    const select = VnfDeploymentWizard.methods.selectOwner.bind(vm)
    select({ selectedAccount: owner.account, selectedDomain: owner.domainid })
    expect(vm.owner).toEqual(owner)
    select({ selectedDomain: 'empty-domain' })
    expect(vm.owner).toBeNull()
  })

  it('loads templates for the selected account without mutating the search filters', async () => {
    const filters = { keyword: 'firewall' }
    getAPI.mockResolvedValue({})
    await DeployVnfAppliance.methods.fetchTemplates.call({ owner, zone: { id: 'zone' } }, 'all', filters)
    expect(getAPI).toHaveBeenCalledWith('listVnfTemplates', expect.objectContaining({
      ...owner, keyword: 'firewall', zoneid: 'zone'
    }))
    expect(filters).toEqual({ keyword: 'firewall' })
  })

  it('scopes deployment choices without changing infrastructure queries', () => {
    const params = DeployVnfAppliance.computed.params.call({ owner, zone: { id: 'zone' } })
    for (const name of ['networks', 'serviceOfferings', 'diskOfferings', 'affinityGroups', 'sshKeyPairs', 'userDatas']) {
      expect(params[name].options).toMatchObject(owner)
    }
    expect(params.hosts.options).not.toHaveProperty('account')
    expect(params.networks.options.canusefordeploy).toBe(true)
  })

  it('keeps the default network lookup scoped to the caller', () => {
    const params = DeployVnfAppliance.computed.params.call({ owner: {} })
    expect(params.networks.options).toMatchObject(store.getters.userInfo)
  })

  it.each([owner, {}])('submits the selected owner or leaves the caller implicit (%j)', async selected => {
    postAPI.mockReset().mockReturnValue(new Promise(() => {}))
    const vm = {
      owner: selected,
      loading: {},
      formRef: { value: { validate: jest.fn().mockResolvedValue() } },
      form: { zoneid: 'zone', templateid: 'template', computeofferingid: 'offering' },
      template: {},
      serviceOffering: {},
      imageType: 'templateid',
      securitygroupids: [],
      sshKeyPairs: [],
      zone: { networktype: 'Basic' },
      $t: key => key
    }
    DeployVnfAppliance.methods.handleSubmit.call(vm, { preventDefault: jest.fn() })
    await Promise.resolve()
    expect(postAPI).toHaveBeenCalledWith('deployVnfAppliance', expect.objectContaining({
      templateid: 'template', serviceofferingid: 'offering', ...selected
    }))
    const payload = postAPI.mock.calls[0][1]
    expect(payload.account).toBe(selected.account)
    expect(payload.domainid).toBe(selected.domainid)
    expect(payload.projectid).toBeUndefined()
  })
})

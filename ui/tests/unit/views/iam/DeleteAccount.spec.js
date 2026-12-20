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

import DeleteAccount from '@/views/iam/DeleteAccount'
import { getAPI, postAPI } from '@/api'

jest.mock('@/api', () => ({ getAPI: jest.fn(), postAPI: jest.fn() }))

describe('DeleteAccount resource summary', () => {
  const createContext = () => ({
    ...DeleteAccount.data(),
    resource: { id: 'account-id', name: 'test', vmtotal: 1 },
    $t: key => key
  })

  beforeEach(() => {
    jest.clearAllMocks()
  })

  it('refreshes counts by account ID and preserves zeroes and VM states', async () => {
    const vm = createContext()
    const account = { id: vm.resource.id, vmtotal: 5, vmrunning: 2, vmstopped: 1, volumetotal: 6, snapshottotal: 0 }
    getAPI.mockResolvedValue({ listaccountsresponse: { account: [account] } })
    await DeleteAccount.methods.fetchResourceCounts.call(vm)

    expect(getAPI).toHaveBeenCalledWith('listAccounts', { id: 'account-id', details: 'resource', listall: true })
    expect(vm.loadingResources).toBe(false)
    expect(DeleteAccount.computed.resourceCounts.call(vm)).toEqual([
      { label: 'label.instances', value: 5 },
      { label: 'label.running.vms', value: 2 },
      { label: 'label.stopped.vms', value: 1 },
      { label: 'label.volumes', value: 6 },
      { label: 'label.snapshots', value: 0 }
    ])
    expect(postAPI).not.toHaveBeenCalled()
  })

  it('keeps network, storage and image counts separate from resource limits', () => {
    const vm = createContext()
    vm.account = { networktotal: 2, vpctotal: 1, iptotal: 3, templatetotal: 4, backuptotal: 5, buckettotal: 0, vmlimit: 9, vmtotal: null }
    expect(DeleteAccount.computed.resourceCounts.call(vm)).toEqual([
      { label: 'label.networks', value: 2 },
      { label: 'label.vpcs', value: 1 },
      { label: 'label.public.ips', value: 3 },
      { label: 'label.templates', value: 4 },
      { label: 'label.backups', value: 5 },
      { label: 'label.buckets', value: 0 }
    ])
  })

  it.each([
    { accounts: [] },
    { accounts: [{ id: 'other-account', vmtotal: 3 }] },
    { accounts: [{ id: 'account-id' }] }
  ])(
    'does not show an empty or unrelated response as zero usage (%j)', async ({ accounts }) => {
      const vm = createContext()
      getAPI.mockResolvedValue({ listaccountsresponse: { account: accounts } })
      await DeleteAccount.methods.fetchResourceCounts.call(vm)
      expect(DeleteAccount.computed.resourceCounts.call(vm)).toEqual([])
      expect(vm.loadingResources).toBe(false)
    }
  )

  it('does not submit while counts are loading and releases the form on failure', async () => {
    const vm = createContext()
    getAPI.mockRejectedValue(new Error('Request failed'))
    const pending = DeleteAccount.methods.fetchResourceCounts.call(vm)
    expect(vm.loadingResources).toBe(true)
    DeleteAccount.methods.handleSubmit.call(vm, { preventDefault: jest.fn() })
    await pending
    expect(vm.loadingResources).toBe(false)
    expect(DeleteAccount.computed.resourceCounts.call(vm)).toEqual([])
    expect(postAPI).not.toHaveBeenCalled()
  })
})

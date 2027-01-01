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

import ZoneWizardLaunchZone from '@/views/infra/zone/ZoneWizardLaunchZone.vue'
import { getAPI, postAPI } from '@/api'
import { isZoneCreated } from '@/utils/zone'
import store from '@/store'

jest.mock('@/api', () => ({ getAPI: jest.fn(), postAPI: jest.fn() }))
jest.mock('@/store', () => ({ getters: {}, commit: jest.fn() }))

describe('Zone wizard resource actions', () => {
  const enabled = { id: 'first', allocationstate: 'Enabled', networktype: 'Advanced' }

  function wizard (zones, hypervisor = 'KVM') {
    postAPI.mockReset().mockResolvedValue({ updatezoneresponse: { zone: enabled } })
    getAPI.mockReset().mockResolvedValue({ listzonesresponse: { zone: [enabled] } })
    store.getters.zones = zones
    store.commit.mockReset().mockImplementation((mutation, value) => {
      if (mutation === 'SET_ZONES') store.getters.zones = value
    })
    return {
      $store: store,
      refreshZoneCache: ZoneWizardLaunchZone.methods.refreshZoneCache,
      stepData: { zoneReturned: { id: enabled.id } },
      prefillContent: { hypervisor },
      enableZone: ZoneWizardLaunchZone.methods.enableZone,
      $emit: jest.fn(),
      $message: { success: jest.fn() },
      $notification: { error: jest.fn() },
      $t: key => key
    }
  }

  it.each(['KVM', 'VMware'])('makes resource actions available after enabling the first %s zone', async hypervisor => {
    const vm = wizard([], hypervisor)
    expect(isZoneCreated()).toBe(false)
    await ZoneWizardLaunchZone.methods.enableZoneAction.call(vm)
    expect(postAPI).toHaveBeenCalledWith('updateZone', { id: enabled.id, allocationstate: 'Enabled' })
    expect(getAPI).toHaveBeenCalledWith('listZones', { pagesize: -1 })
    expect(store.commit).toHaveBeenCalledWith('SET_ZONES', [enabled])
    expect(isZoneCreated()).toBe(true)
    expect(vm.$emit).toHaveBeenCalledWith(hypervisor === 'KVM' ? 'nextPressed' : 'closeAction')
  })

  it('replaces stale entries with the current zone list before advancing', async () => {
    const vm = wizard([{ id: 'deleted' }])
    const zones = [{ id: 'other' }, { ...enabled, securitygroupsenabled: true }]
    getAPI.mockResolvedValue({ listzonesresponse: { zone: zones } })
    await ZoneWizardLaunchZone.methods.enableZoneAction.call(vm)
    expect(store.commit).toHaveBeenCalledTimes(1)
    expect(store.getters.zones).toEqual(zones)
    expect(vm.$emit).toHaveBeenCalledWith('nextPressed')
    expect(store.commit.mock.invocationCallOrder[0]).toBeLessThan(vm.$emit.mock.invocationCallOrder[0])
  })

  it('still finishes activation when the zone refresh fails', async () => {
    const vm = wizard([], 'VMware')
    getAPI.mockRejectedValue(new Error('refresh failed'))
    await ZoneWizardLaunchZone.methods.enableZoneAction.call(vm)
    expect(store.getters.zones).toEqual([enabled])
    expect(isZoneCreated()).toBe(true)
    expect(vm.$emit).toHaveBeenCalledWith('closeAction')
    expect(vm.$notification.error).not.toHaveBeenCalled()
  })

  it('keeps existing zones when the refresh fails after adding a zone', async () => {
    const other = { id: 'other' }
    const vm = wizard([other])
    getAPI.mockRejectedValue(new Error('refresh failed'))
    await ZoneWizardLaunchZone.methods.enableZoneAction.call(vm)
    expect(store.getters.zones).toEqual([other, enabled])
    expect(vm.$emit).toHaveBeenCalledWith('nextPressed')
  })

  it('updates the cached zone without duplicates when the refresh returns no zones', async () => {
    const other = { id: 'other' }
    const cached = [{ ...enabled, allocationstate: 'Disabled' }, other]
    const vm = wizard(cached)
    getAPI.mockResolvedValue({ listzonesresponse: { count: 0 } })
    await ZoneWizardLaunchZone.methods.enableZoneAction.call(vm)
    expect(store.getters.zones).toEqual([enabled, other])
    expect(cached[0].allocationstate).toBe('Disabled')
  })

  it('keeps actions hidden when enabling the first zone fails', async () => {
    const vm = wizard([])
    postAPI.mockRejectedValue({ response: { headers: { 'x-description': 'activation failed' } } })
    await ZoneWizardLaunchZone.methods.enableZoneAction.call(vm)
    expect(getAPI).not.toHaveBeenCalled()
    expect(store.commit).not.toHaveBeenCalled()
    expect(isZoneCreated()).toBe(false)
    expect(vm.$notification.error).toHaveBeenCalled()
  })
})

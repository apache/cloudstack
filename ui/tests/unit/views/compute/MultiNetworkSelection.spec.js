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

import MultiNetworkSelection from '@/views/compute/wizard/MultiNetworkSelection'

jest.mock('@/components/CheckBoxInputPair', () => ({}))
jest.mock('@/api', () => ({}))

const guestNetworks = [
  { id: 'missing-uri', type: 'Shared', state: 'Setup' },
  { id: 'allocated', type: 'Shared', state: 'Allocated', broadcasturi: 'vlan://untagged' },
  { id: 'shared', type: 'Shared', state: 'Setup', broadcasturi: 'vlan://untagged' },
  { id: 'l2', type: 'L2', state: 'Setup', broadcasturi: 'vlan://untagged' },
  { id: 'tagged', type: 'Isolated', state: 'Implemented', broadcasturi: 'vlan://23' },
  { id: 'private', type: 'Isolated', state: 'Implemented', broadcasturi: 'pvlan://23-i42' }
]

const mapNetworks = (nic, networks = guestNetworks, hypervisor = 'VMware') => {
  const context = {
    ...MultiNetworkSelection.methods,
    items: [{ id: 'nic1', ...nic }],
    networks,
    filterMatchKey: 'broadcasturi',
    filterUnimplementedNetworks: true,
    hypervisor,
    indexNum: 1,
    ipAddressesEnabled: {},
    sendValuesTimed: jest.fn(),
    $emit: jest.fn()
  }
  context.orderNetworks()
  return context
}

describe('VM import network mapping', () => {
  it.each([0, '0'])('matches VLAN %p to eligible untagged networks only', vlanid => {
    const context = mapNetworks({ vlanid })
    expect(context.validNetworks.nic1.map(network => network.id)).toEqual(['shared', 'l2'])
    context.sendValues()
    expect(context.$emit).toHaveBeenCalledWith('select-multi-network', {
      nic1: { network: 'shared', ipAddress: 'auto' }
    })
  })

  it.each(['vlan://0', 'vlan://Untagged'])('accepts the explicit broadcast URI %s for VLAN 0', broadcasturi => {
    const context = mapNetworks({ vlanid: 0 }, [{ ...guestNetworks[2], broadcasturi }])
    expect(context.values.nic1).toBe('shared')
  })

  it('keeps a missing VLAN distinct from VLAN 0', () => {
    const context = mapNetworks({}, [guestNetworks[2]])
    expect(context.validNetworks.nic1).toEqual([])
  })

  it('does not use a missing broadcast URI as an untagged network', () => {
    const context = mapNetworks({ vlanid: 0 }, [guestNetworks[0]])
    expect(context.validNetworks.nic1).toEqual([])
    expect(context.values.nic1).toBeNull()
  })

  it('does not assign an IP address on an untagged L2 network', () => {
    const context = mapNetworks({ vlanid: 0 }, [guestNetworks[3]])
    context.sendValues()
    expect(context.$emit).toHaveBeenCalledWith('select-multi-network', { nic1: { network: 'l2' } })
  })

  it.each([
    ['vlan://23', 'tagged'],
    ['pvlan://23-i42', 'private']
  ])('keeps the exact broadcast match for %s', (broadcasturi, id) => {
    expect(mapNetworks({ vlanid: 23, broadcasturi }).values.nic1).toBe(id)
  })

  it('preserves the KVM fallback when no broadcast URI matches', () => {
    const context = mapNetworks({ vlanid: 0 }, [guestNetworks[4]], 'KVM')
    expect(context.unableToMatch).toBe(true)
    expect(context.values.nic1).toBe('tagged')
  })
})

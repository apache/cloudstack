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

import { api } from '@/api'

async function findObject (apiName, id, params) {
  try {
    const allParams = { ...params, listAll: true, showremoved: true, id }
    const json = await api(apiName, allParams)
    const responseName = Object.keys(json).find(key => key.endsWith('response')) || apiName.toLowerCase() + 'response'
    const response = json?.[responseName]
    if (!response) {
      return null
    }
    const objectName = Object.keys(response).find(key => key !== 'count')
    if (!objectName || !Array.isArray(response[objectName])) {
      return null
    }
    return response[objectName].find(item => item.id === id) || null
  } catch (e) {
    return null
  }
}

export function validateLinks (router, isStatic, resource) {
  const validLinks = {
    volume: false
  }

  if (isStatic) {
    return validLinks
  }

  if (resource.volumeid && router.resolve('/volume/' + resource.volumeid).matched[0].redirect !== '/exception/404') {
    if (resource.volumestate) {
      validLinks.volume = resource.volumestate !== 'Expunged'
    } else {
      validLinks.volume = true
    }
  }

  return validLinks
}

export async function validateLinksAsync (router, isStatic, resource) {
  const validLinks = {
    volume: false,
    template: false,
    templateRemoved: false,
    iso: false,
    isoRemoved: false
  }
  const pendingChecks = []

  if (isStatic) {
    return validLinks
  }

  if (resource.volumeid && router.resolve('/volume/' + resource.volumeid).matched[0].redirect !== '/exception/404') {
    if (resource.volumestate) {
      validLinks.volume = resource.volumestate !== 'Expunged'
    } else {
      validLinks.volume = true
    }
  }

  if (resource.templateid) {
    const isIso = resource.templateformat === 'ISO'
    const templatePath = (isIso ? '/iso/' : '/template/') + resource.templateid
    if (router.resolve(templatePath).matched[0].redirect !== '/exception/404') {
      const apiName = isIso ? 'listIsos' : 'listTemplates'
      const params = isIso ? { isofilter: 'executable' } : { templatefilter: 'executable' }
      pendingChecks.push(
        findObject(apiName, resource.templateid, params).then(template => {
          validLinks.template = Boolean(template)
          validLinks.templateRemoved = Boolean(template?.removed)
        })
      )
    }
  }

  if (resource.isoid) {
    const isoPath = '/iso/' + resource.isoid
    if (router.resolve(isoPath).matched[0].redirect !== '/exception/404') {
      pendingChecks.push(
        findObject('listIsos', resource.isoid, { isofilter: 'executable' }).then(iso => {
          validLinks.iso = Boolean(iso)
          validLinks.isoRemoved = Boolean(iso?.removed)
        })
      )
    }
  }

  if (pendingChecks.length) {
    await Promise.all(pendingChecks).catch(error => {
      console.error('Error validating links:', error)
    })
  }

  return validLinks
}

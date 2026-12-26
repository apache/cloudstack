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
package org.apache.cloudstack.utils.numa;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

import org.apache.commons.lang3.StringUtils;

/**
 * Reads and writes CPU lists in the form the Linux kernel and libvirt use, such as "0-3,8,10-11".
 */
public final class CpuList {

    private CpuList() {
    }

    /**
     * @return the CPUs in ascending order, without duplicates; empty for a blank list
     * @throws IllegalArgumentException when the list is not a valid CPU list
     */
    public static List<Integer> parse(String list) {
        TreeSet<Integer> cpus = new TreeSet<>();
        if (StringUtils.isBlank(list)) {
            return new ArrayList<>(cpus);
        }
        for (String part : list.trim().split(",")) {
            String range = part.trim();
            try {
                int dash = range.indexOf('-');
                int first = Integer.parseInt(dash < 0 ? range : range.substring(0, dash).trim());
                int last = dash < 0 ? first : Integer.parseInt(range.substring(dash + 1).trim());
                if (first < 0 || last < first) {
                    throw new IllegalArgumentException(String.format("Invalid CPU list '%s'", list));
                }
                for (int cpu = first; cpu <= last; cpu++) {
                    cpus.add(cpu);
                }
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(String.format("Invalid CPU list '%s'", list), e);
            }
        }
        return new ArrayList<>(cpus);
    }

    /**
     * @return the CPUs as a compact list such as "0-3,8"; an empty string for no CPUs
     */
    public static String format(Collection<Integer> cpus) {
        StringBuilder list = new StringBuilder();
        Integer first = null;
        Integer previous = null;
        for (Integer cpu : new TreeSet<>(cpus)) {
            if (first == null) {
                first = cpu;
            } else if (cpu != previous + 1) {
                appendRange(list, first, previous);
                first = cpu;
            }
            previous = cpu;
        }
        if (first != null) {
            appendRange(list, first, previous);
        }
        return list.toString();
    }

    private static void appendRange(StringBuilder list, int first, int last) {
        if (list.length() > 0) {
            list.append(',');
        }
        list.append(first);
        if (last > first) {
            list.append('-').append(last);
        }
    }
}

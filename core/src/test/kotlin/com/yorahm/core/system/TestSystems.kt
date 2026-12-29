package com.yorahm.core.system

import com.yorahm.core.hc.HcSystem

/** Session systems beside hc, whose adapters are test resources: with them the commands are known not to be about hc. */
object TestSystems {
    /** It has real terminals, which keeper.py keeps, and cannot show what stands on them. The phone does not type there. */
    val small = ListedSystem("small", "s", Adapter("/contract/small.py"))

    /** It says what a test has put into its files, notes what it was asked, and is one that the phone types in. */
    val noted = ListedSystem("noted", "n", Adapter(NOTED, NOTED, NOTED, presses = NOTED))

    /** A phone that knows them all. */
    val all = SessionSystems(listOf(HcSystem, small, noted))
}

private val NOTED = Adapter("/contract/noted.py").reads

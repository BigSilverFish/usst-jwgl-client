package cn.edu.usst.jwgl.receiver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseReminderAccountIsolationTest {

    @Test
    fun shouldDeliverReminderForAccount_enforcesStrictStudentMatch() {
        assertTrue(CourseReminderReceiver.shouldDeliverReminderForAccount("2400000001", "2400000001"))
        assertTrue(CourseReminderReceiver.shouldDeliverReminderForAccount(" 2400000001 ", "2400000001"))
        assertFalse(CourseReminderReceiver.shouldDeliverReminderForAccount("2400000002", "2400000001"))
        assertFalse(CourseReminderReceiver.shouldDeliverReminderForAccount("2400000001", ""))
        assertFalse(CourseReminderReceiver.shouldDeliverReminderForAccount(null, ""))
        assertTrue(CourseReminderReceiver.shouldDeliverReminderForAccount(null, "2400000001"))
    }
}

package com.rahatai.plus

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

data class ContactMatch(val name: String, val number: String)

object ContactsHelper {

    fun findContactByName(context: Context, spokenName: String): ContactMatch? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        val rawQuery = spokenName.trim()
        if (rawQuery.isEmpty()) return null

        val queryLower = rawQuery.lowercase()
        val queryRoman = banglaToBasicLatin(rawQuery).lowercase()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        var bestPartial: ContactMatch? = null

        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            null
        )?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)

            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx)?.trim().orEmpty()
                val number = cursor.getString(numIdx)?.trim().orEmpty()
                if (name.isEmpty() || number.isEmpty()) continue

                val nameLower = name.lowercase()
                val nameRoman = banglaToBasicLatin(name).lowercase()

                if (nameLower == queryLower || nameRoman == queryRoman) {
                    return ContactMatch(name, number)
                }

                if (bestPartial == null && (
                        nameLower.contains(queryLower) ||
                        queryLower.contains(nameLower) ||
                        (queryRoman.length >= 2 && nameRoman.contains(queryRoman))
                    )
                ) {
                    bestPartial = ContactMatch(name, number)
                }
            }
        }

        return bestPartial
    }

    private fun banglaToBasicLatin(input: String): String {
        val map = mapOf(
            '\u0985' to "o", '\u0986' to "a", '\u0987' to "i", '\u0988' to "i",
            '\u0989' to "u", '\u098A' to "u", '\u098F' to "e", '\u0990' to "oi",
            '\u0993' to "o", '\u0994' to "ou",
            '\u0995' to "k", '\u0996' to "kh", '\u0997' to "g", '\u0998' to "gh", '\u0999' to "ng",
            '\u099A' to "ch", '\u099B' to "ch", '\u099C' to "j", '\u099D' to "jh", '\u099E' to "n",
            '\u099F' to "t", '\u09A0' to "th", '\u09A1' to "d", '\u09A2' to "dh", '\u09A3' to "n",
            '\u09A4' to "t", '\u09A5' to "th", '\u09A6' to "d", '\u09A7' to "dh", '\u09A8' to "n",
            '\u09AA' to "p", '\u09AB' to "f", '\u09AC' to "b", '\u09AD' to "bh", '\u09AE' to "m",
            '\u09AF' to "j", '\u09B0' to "r", '\u09B2' to "l", '\u09B6' to "sh",
            '\u09B7' to "sh", '\u09B8' to "s", '\u09B9' to "h",
            '\u09DC' to "r", '\u09DD' to "r", '\u09DF' to "y", '\u09BC' to "", '\u0982' to "ng",
            '\u09BE' to "a", '\u09BF' to "i", '\u09C0' to "i", '\u09C1' to "u", '\u09C2' to "u",
            '\u09C7' to "e", '\u09C8' to "oi", '\u09CB' to "o", '\u09CC' to "ou", '\u09CD' to ""
        )
        val sb = StringBuilder()
        for (ch in input) {
            sb.append(map[ch] ?: ch)
        }
        return sb.toString()
    }
}

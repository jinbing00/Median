# -*- coding: utf-8 -*-
"""Signature lookup for static_checks assertions.

A method that moved into a superclass or a controller may be protected or
package-private, so every lookup tries the private, protected and bare forms.
"""


def sidx(haystack, needle, *args):
    for form in (needle, needle.replace('private ', 'protected '), needle.replace('private ', '')):
        i = haystack.find(form, *args)
        if i >= 0:
            return i
    raise ValueError('substring not found: ' + needle)

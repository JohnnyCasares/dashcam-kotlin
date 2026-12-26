package dev.dashcam.poc.domain

/** As version 6.2 wrote it, on an emulator whose battery, heat, screen and charger were changed by hand. */
internal val PHONE_LOG_OF_6_2 = """
# Colmena 6.2: battery and heat log of one recording
# Phone: unknown Android SDK built for x86_64, Android 13 (API 33)
# Chosen: quality high, cameras rear, clip length 1m
# Battery, temperature and heat are those of the whole phone. Android does not tell an app how much battery it uses itself.
# charge_uah and current_ua are as the phone tells them: how exact they are, their unit and the sign of current_ua differ between phones. A 0 that never changes can mean that the phone does not tell.
# app_cpu_ms counts from the start of the app and leaves out the camera and the video encoder.
# A clip runs from its first to its last picture; clip_clock_ms is the same by the phone's clock. clip_gap_before_ms is the time between two pictures across two clips.
time,event,recorded_ms,battery_percent,charge_uah,current_ua,power,charging,battery_temperature_c,heat_status,heat_headroom,app_cpu_ms,free_storage_bytes,free_memory_bytes,screen_on,sound,trip_log,clip,clip_start_ms,clip_length_ms,clip_clock_ms,clip_gap_before_ms,clip_pictures,clip_pauses_over_100_ms,clip_longest_pause_ms
2026-12-24T20:12:56.628Z,start,0,80,10000,900000,battery,0,30.5,none,0.43,71741,5834088448,1075806208,1,on,1,,,,,,,,
2026-12-24T20:13:27.539Z,regular,30196,79,10000,900000,battery,0,32.0,none,0.43,80857,5832941568,1076801536,1,on,1,,,,,,,,
2026-12-24T20:13:31.377Z,heat,33591,79,10000,900000,battery,0,32.0,moderate,0.43,82039,5832847360,1076412416,1,on,1,,,,,,,,
2026-12-24T20:13:43.381Z,screen_off,45282,79,10000,900000,battery,0,32.0,moderate,0.43,85647,5832568832,1078738944,0,on,1,,,,,,,,
2026-12-24T20:13:51.792Z,screen_on,54979,79,10000,900000,battery,0,32.0,moderate,0.43,86818,5832204288,1077116928,1,on,1,,,,,,,,
2026-12-24T20:13:57.683Z,clip,59996,79,10000,900000,battery,0,32.0,moderate,0.43,88840,5831675904,1077964800,1,on,1,1,0,60084,60452,,1227,37,233
2026-12-24T20:13:57.754Z,regular,60206,79,10000,900000,battery,0,32.0,moderate,,88876,5831671808,1077964800,1,on,1,,,,,,,,
2026-12-24T20:14:06.744Z,heat,69553,78,10000,900000,battery,0,36.5,none,0.43,91676,5831475200,1075388416,1,on,1,,,,,,,,
2026-12-24T20:14:27.292Z,regular,90312,78,10000,900000,battery,0,36.5,none,0.43,98472,5830987776,1073872896,1,on,1,,,,,,,,
2026-12-24T20:14:57.069Z,regular,120342,77,10000,900000,battery,0,36.5,none,0.43,108276,5830238208,1105825792,1,on,1,,,,,,,,
2026-12-24T20:14:57.534Z,clip,120780,77,10000,900000,battery,0,36.5,none,,108434,5829816320,1106178048,1,on,1,2,60130,60683,59763,46,1320,17,146
2026-12-24T20:15:04.282Z,stop,127422,77,10000,900000,battery,0,36.5,none,0.43,110771,5829644288,1077071872,1,,1,,,,,,,,
2026-12-24T20:15:04.419Z,charger_on,127422,77,10000,900000,mains,0,36.5,none,,110809,5829640192,1077190656,1,,1,,,,,,,,
2026-12-24T20:15:04.740Z,clip,127422,77,10000,900000,mains,0,36.5,none,,110928,5829640192,1076846592,1,,1,3,120847,6801,6998,33,171,1,123
""".removePrefix("\n")

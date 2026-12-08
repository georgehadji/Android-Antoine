# Python calls EventSink.event by name through Chaquopy, which R8 can't see.
-keep class antoine.ytdlp.EventSink { public *; }

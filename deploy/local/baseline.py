"""Initial empty E restriction snapshots, only for this freshly created classroom database."""
def initial(s):
 assert s.run.startswith('Local-teamcfg-') and s.host=='127.0.0.1'
 with s.admin_connect() as db,db.cursor() as cur:
  for room in sorted(s.layouts):
   cur.execute('SELECT snapshot_version FROM campus_governance.restriction_snapshot_state WHERE room_id=%s AND layout_version=1',(room,))
   if cur.fetchone():continue
   cur.execute('SELECT COUNT(*) FROM campus_governance.seat_restriction WHERE room_id=%s AND layout_version=1',(room,))
   if cur.fetchone()[0]:raise RuntimeError('Missing snapshot on populated room')
   cur.execute('INSERT INTO campus_governance.restriction_snapshot_state(room_id,layout_version,snapshot_version,updated_at) VALUES(%s,1,1,UTC_TIMESTAMP(3))',(room,))
 s.log('E initial layout snapshots',rooms=len(s.layouts))

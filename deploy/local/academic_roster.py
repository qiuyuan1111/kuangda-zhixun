"""Expose the same successful export in two views. Video assignments stay independent."""
import json
from ten_school import RoomCollection, PAIRS

class AcademicCollection(RoomCollection):
    def snapshot(self, pair='', day=''):
        data = super().snapshot(pair, day)
        data['academicRooms'] = None
        data['academicCount'] = None
        if data['pair'] not in PAIRS or not data['captured']:
            return data
        try:
            comparison = self.read(data['pair'], data['date'])
            count = comparison.get('academicCount')
            if type(count) is not int or count < 0 or comparison.get('captured')!=data['captured']:
                return data
            data['academicCount'] = count
            export = json.loads((self.directory / ('academic-' + data['pair'] + '.json')).read_bytes())
            if any(export[k] != comparison[k] for k in ('captured','date','pair','week','term','academicCount')):
                return data
            rows = export['academicRooms']
            if not isinstance(rows,list) or len(rows)!=count:
                return data
            clean, capacities = [], {}
            for row in rows:
                room,building,capacity = row['room'],row['building'],row['academic']
                if (building not in ('B1','B2','B3','B4','B5') or not isinstance(room,str)
                        or not room.startswith(building) or room in capacities
                        or (capacity is not None and (type(capacity) is not int or capacity < 0))):
                    return data
                capacities[room] = capacity
                clean.append(dict(room=room,building=building,academic=capacity,online='线上' in room))
            if any((r['room'] in capacities) != r['listed'] or capacities.get(r['room']) != r['academic']
                   for r in data['rooms']):
                return data
            data['academicRooms'] = clean
        except (OSError,ValueError,KeyError,TypeError,AttributeError):
            pass
        return data

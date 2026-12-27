"""Run the original two-client enrollment workflow against the isolated test deployment."""
import json

import lab
from browser_lab import run
from verify_social import wait_for

def enrollment(t):
    uid=t.add('author')
    t.browser('creator-enrollment-live',(24200,),dict(CREATOR_IT_USER=t.names['author'],
        CREATOR_IT_PASS=t.secret,CREATOR_IT_ADMIN='demo_admin',CREATOR_IT_ADMIN_PASS=lab.config()['DEMO_PASSWORD']))
    result=t.sql('user',"""SELECT id,status,sample_type,reviewer_user_id,post_id FROM creator_application
        WHERE applicant_user_id=%s ORDER BY id""",uid)
    assert len(result)==2
    assert [(status,kind,review) for _,status,kind,review,_ in result]==[
        ('REJECTED','POST',t.user('admin')),('APPROVED','DRAFT',t.user('admin'))]
    assert t.sql('promotion','SELECT COUNT(*) FROM community_post WHERE author_user_id=%s',uid)==((3,),)
    assert t.sql('promotion','SELECT author_user_id FROM community_post WHERE id=%s',result[0][-1])==((uid,),)
    assert t.sql('user',"SELECT COUNT(*) FROM user_role WHERE user_id=%s AND role='CREATOR'",uid)==((1,),)
    wait_for(lambda:t.sql('promotion','SELECT creator_role FROM author_card WHERE id=%s',uid)==((1,),))
    assert t.sql('promotion','SELECT COUNT(*) FROM cooperation WHERE creator_user_id=%s',uid)==((0,),)
    net=json.loads((t.proof/'network.json').read_text('utf8'))
    assert sum(r['status']>=400 for r in net['records'])==0
    t.report.update(applications=result,posts=3,activeGrants=1,cooperations=0,responses=len(net['records']))
    assert len(t.report['browser']['captures'])==8

if __name__=='__main__':run('enrollment',enrollment)
